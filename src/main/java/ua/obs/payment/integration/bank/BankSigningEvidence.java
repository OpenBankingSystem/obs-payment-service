package ua.obs.payment.integration.bank;

import com.google.protobuf.util.JsonFormat;
import com.google.protobuf.util.Timestamps;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.Set;
import java.util.UUID;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import ua.obs.payment.domain.PaymentProblem;
import ua.obs.payment.domain.PaymentSnapshot;
import ua.obs.payment.domain.PaymentTestSigningPolicy;
import ua.obs.payment.domain.StandingOrderMandate;
import ua.obs.payment.integration.bankwire.SubmitPaymentBankRequest;
import ua.obs.payment.integration.bankwire.TestBankApproval;
import ua.obs.payment.integration.bankwire.VerifiedBankSignature;
import ua.obs.payment.integration.esignwire.AuthorizationEvidence;
import ua.obs.payment.transport.PaymentWireMapper;
import ua.obs.payment.transport.StandingOrderWireMapper;

/** Bind trusted eSign evidence to the exact outbound instruction without rebuilding signed bytes. */
final class BankSigningEvidence {
    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();
    private static final Set<String> ENVELOPE_FIELDS = Set.of("schema", "clientId", "resourceType",
            "resourceId", "resourceRevision", "contentHash", "payloadBase64");
    private static final int MAX_SIGNATURES = 50;
    record Reference(UUID requestId, boolean testSigning) {}

    static Reference reference(String reference, PaymentTestSigningPolicy policy) {
        boolean test = reference != null && reference.startsWith("esign-test:");
        if (test) policy.requireEnabled();
        String prefix = test ? "esign-test:" : "esign:";
        if (reference == null || !reference.startsWith(prefix)) throw invalid();
        return new Reference(identifier(reference.substring(prefix.length())), test);
    }

    static SubmitPaymentBankRequest.Builder bind(PaymentSnapshot payment, StandingOrderMandate mandate, Reference reference,
            AuthorizationEvidence evidence, PaymentTestSigningPolicy policy, SubmitPaymentBankRequest.Builder request) {
        // A scheduled payment is covered by the signature of its standing order.
        String type = mandate == null ? "PAYMENT" : "STANDING_ORDER", resource = (mandate == null ? payment.id() : mandate.orderId()).toString();
        String hash = mandate == null ? payment.contentHash() : mandate.contentHash(); long latest = mandate == null ? payment.revision() : mandate.revision();
        if (evidence == null || !reference.requestId().toString().equals(evidence.getRequestId())
                || !payment.clientId().toString().equals(evidence.getClientId())
                || !type.equals(evidence.getResourceType())
                || !resource.equals(evidence.getResourceId())
                || evidence.getResourceRevision() < 1 || evidence.getResourceRevision() > latest
                || !hash.equals(evidence.getContentHash())
                || !evidence.getSigningHash().matches("[a-f0-9]{64}")
                || evidence.getSignedContent().isEmpty() || evidence.getSignedContent().size() > 3 * 1024 * 1024
                || reference.testSigning() != evidence.getTestSigning()) throw invalid();
        if (evidence.getTestSigning()) policy.requireEnabled();
        Set<String> states = evidence.getTestSigning() ? Set.of("TEST_AUTHORIZING", "TEST_AUTHORIZED")
                : Set.of("AUTHORIZING", "AUTHORIZED");
        if (!states.contains(evidence.getState())) throw invalid();
        try {
            byte[] signed = evidence.getSignedContent().toByteArray();
            if (!HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(signed)).equals(evidence.getSigningHash())) throw invalid();
            boolean matrix = evidence.hasMatrixSessionId();
            if (matrix) { UUID.fromString(evidence.getMatrixSessionId()); if (evidence.getMatrixRevision() < 1) throw invalid(); }
            JsonNode envelope = JSON.readTree(utf8(signed));
            int fieldCount = ENVELOPE_FIELDS.size() + (evidence.getTestSigning() ? 1 : 0);
            if (!envelope.isObject() || envelope.size() != fieldCount
                    || !ENVELOPE_FIELDS.stream().allMatch(envelope::has)
                    || (evidence.getTestSigning() && !text(envelope, "signingMode").equals("TEST"))
                    || !text(envelope, "schema").equals("obs-esign-envelope-v1")
                    || !text(envelope, "clientId").equals(evidence.getClientId())
                    || !text(envelope, "resourceType").equals(evidence.getResourceType())
                    || !text(envelope, "resourceId").equals(evidence.getResourceId())
                    || !text(envelope, "contentHash").equals(evidence.getContentHash())
                    || !envelope.path("resourceRevision").isIntegralNumber()
                    || !envelope.path("resourceRevision").canConvertToLong()
                    || envelope.path("resourceRevision").longValue() != evidence.getResourceRevision()) throw invalid();
            byte[] payload = decode(text(envelope, "payloadBase64"), 2 * 1024 * 1024);
            String payloadJson = utf8(payload);
            if (!JSON.readTree(payloadJson).isObject()) throw invalid();
            if (mandate == null) {
                var data = ua.obs.payment.api.v1.PaymentData.newBuilder();
                JsonFormat.parser().merge(payloadJson, data);
                if (!data.build().equals(PaymentWireMapper.data(payment.data()))) throw invalid();
            } else scheduled(payment, mandate, payloadJson, request);
            Set<String> users = new HashSet<>();
            if (evidence.getTestSigning()) {
                if (evidence.getSignaturesCount() != 0 || evidence.getTestApprovalsCount() == 0
                        || evidence.getTestApprovalsCount() > MAX_SIGNATURES) throw invalid();
                for (var approval : evidence.getTestApprovalsList()) {
                    identifier(approval.getUserId());
                    if (!users.add(approval.getUserId() + approval.getGroupId()) || !approval.hasApprovedAt()
                            || !Timestamps.isValid(approval.getApprovedAt())) throw invalid();
                    var sent = TestBankApproval.newBuilder().setUserId(approval.getUserId()).setApprovedAt(approval.getApprovedAt());
                    group(evidence, envelope, matrix, approval.hasGroupId(), approval.getGroupId(), approval.getUserId(), approval.getSignedContent());
                    if (matrix) sent.setGroupId(approval.getGroupId()).setSignedBody(approval.getSignedContent());
                    request.addTestApprovals(sent);
                }
            } else {
                if (evidence.getTestApprovalsCount() != 0 || evidence.getSignaturesCount() == 0
                        || evidence.getSignaturesCount() > MAX_SIGNATURES) throw invalid();
                for (var signature : evidence.getSignaturesList()) {
                    identifier(signature.getUserId()); identifier(signature.getKeyId());
                    decode(signature.getCertificateBase64(), 64 * 1024);
                    decode(signature.getSignatureBase64(), 4 * 1024 * 1024);
                    if (!users.add(signature.getUserId() + signature.getGroupId()) || !signature.hasVerifiedAt()
                            || !Timestamps.isValid(signature.getVerifiedAt())) throw invalid();
                    group(evidence, envelope, matrix, signature.hasGroupId(), signature.getGroupId(), signature.getUserId(), signature.getSignedContent());
                    var sent = VerifiedBankSignature.newBuilder().setUserId(signature.getUserId())
                            .setKeyId(signature.getKeyId()).setCertificateBase64(signature.getCertificateBase64())
                            .setSignatureBase64(signature.getSignatureBase64()).setVerifiedAt(signature.getVerifiedAt());
                    if (matrix) sent.setGroupId(signature.getGroupId()).setSignedBody(signature.getSignedContent());
                    request.addSignatures(sent);
                }
            }
            return request.setSignedBody(evidence.getSignedContent()).setSigningHash(evidence.getSigningHash())
                    .setTestSigning(evidence.getTestSigning());
        } catch (PaymentProblem problem) {
            throw problem;
        } catch (Exception exception) {
            throw invalid();
        }
    }

    /** The bytes signed for a group must be this very envelope plus the matrix payload naming the group and the signer. */
    private static void group(AuthorizationEvidence evidence, JsonNode envelope, boolean matrix, boolean present, String groupId,
            String userId, com.google.protobuf.ByteString content) throws java.nio.charset.CharacterCodingException {
        if (matrix != present || matrix == content.isEmpty()) throw invalid();
        if (!matrix) return;
        if (content.size() > 3 * 1024 * 1024) throw invalid();
        JsonNode signed = JSON.readTree(utf8(content.toByteArray()));
        if (!signed.isObject() || signed.size() != envelope.size() + 1 || !text(signed, "schema").equals("obs-esign-envelope-v2")) throw invalid();
        for (var field : envelope.properties())
            if (!field.getKey().equals("schema") && !field.getValue().equals(signed.get(field.getKey()))) throw invalid();
        String expected = String.join("\n", "obs-signature-matrix-v1", evidence.getClientId(), evidence.getMatrixSessionId(),
                Long.toString(evidence.getMatrixRevision()), evidence.getResourceType(), evidence.getResourceId(),
                Long.toString(evidence.getResourceRevision()), evidence.getContentHash(), groupId, userId);
        if (!utf8(decode(text(signed, "matrixPayloadBase64"), 4096)).equals(expected)) throw invalid();
    }

    /** The payment must be exactly what the signed order gives for this number, close to its scheduled day. */
    private static void scheduled(PaymentSnapshot payment, StandingOrderMandate mandate, String payloadJson, SubmitPaymentBankRequest.Builder request) throws Exception {
        var signed = ua.obs.payment.api.v1.StandingOrderData.newBuilder();
        JsonFormat.parser().merge(payloadJson, signed);
        var data = mandate.data(); var day = payment.data().documentDate();
        if (!signed.build().equals(StandingOrderWireMapper.data(data)) || mandate.number() < 1 || mandate.number() > data.schedule().count()
                || !data.schedule().date(mandate.number()).equals(mandate.nominalDate()) || day.isBefore(mandate.nominalDate().minusDays(14))
                || !data.payment(mandate.number(), day).equals(payment.data())) throw invalid();
        request.setStandingOrder(ua.obs.payment.integration.bankwire.StandingOrderAuthorization.newBuilder().setStandingOrderId(mandate.orderId().toString())
                .setContentHash(mandate.contentHash()).setNumber(mandate.number()).setNominalDate(mandate.nominalDate().toString()).setData(signed));
    }

    private static UUID identifier(String value) {
        try {
            UUID id = UUID.fromString(value);
            if (id.version() != 7 || id.variant() != 2 || !id.toString().equals(value)) throw invalid();
            return id;
        } catch (RuntimeException exception) { throw invalid(); }
    }
    private static String text(JsonNode node, String field) {
        JsonNode value = node.path(field);
        if (!value.isString()) throw invalid();
        return value.stringValue();
    }
    private static byte[] decode(String value, int maximum) {
        if (value.isEmpty() || value.length() > ((long) maximum + 2) / 3 * 4) throw invalid();
        byte[] bytes = Base64.getDecoder().decode(value);
        if (bytes.length == 0 || bytes.length > maximum) throw invalid();
        return bytes;
    }
    private static String utf8(byte[] bytes) throws java.nio.charset.CharacterCodingException {
        return StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString();
    }
    private static PaymentProblem invalid() { return new PaymentProblem(409, "INVALID_SIGNING_EVIDENCE"); }
}
