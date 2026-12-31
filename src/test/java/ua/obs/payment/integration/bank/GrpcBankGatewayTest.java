package ua.obs.payment.integration.bank;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.google.protobuf.ByteString;
import com.google.protobuf.Timestamp;
import com.google.protobuf.util.JsonFormat;
import io.grpc.Server;
import io.grpc.Status;
import io.grpc.netty.GrpcSslContexts;
import io.grpc.netty.NettyServerBuilder;
import io.grpc.stub.StreamObserver;
import io.netty.handler.ssl.ClientAuth;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;
import ua.obs.payment.domain.Party;
import ua.obs.payment.domain.DomesticDetails;
import ua.obs.payment.domain.PaymentCategory;
import ua.obs.payment.domain.TransferPriority;
import ua.obs.payment.domain.PaymentProblem;
import ua.obs.payment.domain.PaymentTestSigningPolicy;
import ua.obs.payment.domain.PaymentData;
import ua.obs.payment.domain.PaymentSnapshot;
import ua.obs.payment.domain.PaymentState;
import ua.obs.payment.domain.PaymentType;
import ua.obs.payment.domain.TaxInfo;
import ua.obs.payment.integration.BankLookup;
import ua.obs.payment.integration.BankResult;
import ua.obs.payment.integration.bankwire.BankLookupStatus;
import ua.obs.payment.integration.bankwire.LookupPaymentBankRequest;
import ua.obs.payment.integration.bankwire.LookupPaymentBankResponse;
import ua.obs.payment.integration.bankwire.PaymentBankConnectorGrpc;
import ua.obs.payment.integration.bankwire.SubmitPaymentBankRequest;
import ua.obs.payment.integration.bankwire.SubmitPaymentBankResponse;
import ua.obs.payment.testsupport.TlsTestMaterial;
import ua.obs.payment.integration.esignwire.AuthorizationEvidence;
import ua.obs.payment.integration.esignwire.VerifiedSignature;
import ua.obs.payment.integration.esignwire.TestApproval;
import ua.obs.payment.transport.PaymentWireMapper;

/** Uses a real TCP gRPC server with required and verified client certificates. */
class GrpcBankGatewayTest {
    static final UUID PAYMENT_ID = UUID.fromString("01900000-0000-7000-8000-000000000001");
    static final UUID CLIENT_ID = UUID.fromString("01900000-0000-7000-8000-000000000002");
    static final UUID USER_ID = UUID.fromString("01900000-0000-7000-8000-000000000003");
    static final UUID ACCOUNT_ID = UUID.fromString("01900000-0000-7000-8000-000000000004");
    static final UUID REQUEST_ID = UUID.fromString("01900000-0000-7000-8000-000000000005");
    static final UUID KEY_ID = UUID.fromString("01900000-0000-7000-8000-000000000006");
    static TlsTestMaterial tls;
    static TlsTestMaterial.Leaf serverCertificate;
    static TlsTestMaterial.Leaf clientCertificate;
    final AtomicReference<AuthorizationEvidence> evidence = new AtomicReference<>();
    final AtomicReference<SubmitPaymentBankRequest> captured = new AtomicReference<>();
    final AtomicReference<SubmitPaymentBankResponse> response = new AtomicReference<>();
    final AtomicReference<LookupPaymentBankRequest> lookupRequest = new AtomicReference<>();
    final AtomicReference<LookupPaymentBankResponse> lookupResponse = new AtomicReference<>();
    final AtomicReference<Status> failure = new AtomicReference<>();
    final AtomicBoolean neverRespond = new AtomicBoolean();
    final AtomicBoolean acceptThenLoseResponse = new AtomicBoolean();
    final AtomicInteger attempts = new AtomicInteger();
    final ConcurrentHashMap<String, SubmitPaymentBankRequest> accepted = new ConcurrentHashMap<>();
    Server connector;
    GrpcBankGateway gateway;

    @BeforeAll static void keys() throws Exception {
        tls = new TlsTestMaterial();
        serverCertificate = tls.leaf("bank-connector", "spiffe://obs.test/bank-connector");
        clientCertificate = tls.leaf("payment-service", "spiffe://obs.test/payment-service");
    }

    @AfterAll static void cleanupKeys() throws Exception { tls.close(); }

    @BeforeEach void setup() throws Exception {
        evidence.set(evidence(payment()));
        response.set(SubmitPaymentBankResponse.newBuilder().setAccepted(true)
                .setBankPaymentId("BANK-123").build());
        connector = NettyServerBuilder.forPort(0).sslContext(GrpcSslContexts.forServer(
                        serverCertificate.certificate().toFile(), serverCertificate.key().toFile())
                .trustManager(tls.authority.toFile()).clientAuth(ClientAuth.REQUIRE).build())
                .addService(new PaymentBankConnectorGrpc.PaymentBankConnectorImplBase() {
                    @Override public void lookupPaymentBank(LookupPaymentBankRequest request,
                                                            StreamObserver<LookupPaymentBankResponse> observer) {
                        lookupRequest.set(request);
                        if (neverRespond.get()) return;
                        if (failure.get() != null) { observer.onError(failure.get().asRuntimeException()); return; }
                        observer.onNext(lookupResponse.get());
                        observer.onCompleted();
                    }
                    @Override public void submitPaymentBank(SubmitPaymentBankRequest request,
                                                            StreamObserver<SubmitPaymentBankResponse> observer) {
                        attempts.incrementAndGet();
                        captured.set(request);
                        if (neverRespond.get()) return;
                        if (failure.get() != null) { observer.onError(failure.get().asRuntimeException()); return; }
                        if (acceptThenLoseResponse.get()) {
                            var previous = accepted.putIfAbsent(request.getPaymentId(), request);
                            if (previous == null) {
                                observer.onError(Status.UNAVAILABLE.withDescription("Outcome lost after acceptance").asRuntimeException());
                                return;
                            }
                            // Recovering a dispatch advances lifecycle revision without altering the instruction.
                            assertThat(request.getClientId()).isEqualTo(previous.getClientId());
                            assertThat(request.getContentHash()).isEqualTo(previous.getContentHash());
                            assertThat(request.getAuthorizationReference()).isEqualTo(previous.getAuthorizationReference());
                            assertThat(request.getData()).isEqualTo(previous.getData());
                            assertThat(request.getSignedBody()).isEqualTo(previous.getSignedBody());
                            assertThat(request.getSigningHash()).isEqualTo(previous.getSigningHash());
                            assertThat(request.getSignaturesList()).isEqualTo(previous.getSignaturesList());
                        }
                        observer.onNext(response.get());
                        observer.onCompleted();
                    }
                }).build().start();
        gateway = gateway(properties(1500));
    }

    @AfterEach void cleanup() throws Exception {
        gateway.close();
        connector.shutdownNow().awaitTermination(5, TimeUnit.SECONDS);
    }

    @Test void uetrIsForwardedAndOnlyAValidBankReplacementIsAccepted() {
        var original = payment();
        var uetr = UUID.fromString("0b1c2d3e-4f50-4a61-8b72-9c83ad94be05");
        var swift = new PaymentSnapshot(original.id(), original.clientId(), original.createdBy(), original.data(), original.state(),
                original.revision(), original.contentHash(), original.authorizationReference(), null, null, original.createdAt(), original.updatedAt(), uetr);
        assertThat(gateway.send(swift).uetr()).isNull();
        assertThat(captured.get().getUetr()).isEqualTo(uetr.toString());
        assertThat(gateway.send(original).accepted()).isTrue();
        assertThat(captured.get().hasUetr()).isFalse();
        var replacement = "1b1c2d3e-4f50-4a61-8b72-9c83ad94be05";
        response.set(response.get().toBuilder().setUetr(replacement).build());
        assertThat(gateway.send(swift).uetr()).hasToString(replacement);
        for (var invalid : java.util.List.of("", "not-a-uuid", "019a0000-0000-7000-8000-000000000005")) {
            response.set(response.get().toBuilder().setUetr(invalid).build());
            assertThat(gateway.send(swift)).as(invalid).isEqualTo(BankResult.retry("INVALID_BANK_CONNECTOR_RESPONSE"));
        }
    }

    @Test void sendsImmutableTypedInstructionOverMutualTls() {
        assertThat(gateway.send(payment())).isEqualTo(new BankResult(true, "BANK-123", "BANK_ACCEPTED", false));
        var request = captured.get();
        assertThat(request.getPaymentId()).isEqualTo(PAYMENT_ID.toString());
        assertThat(request.getClientId()).isEqualTo(CLIENT_ID.toString());
        assertThat(request.getRevision()).isEqualTo(6);
        assertThat(request.getContentHash()).isEqualTo("a".repeat(64));
        assertThat(request.getAuthorizationReference()).isEqualTo("esign:" + REQUEST_ID);
        assertThat(request.getCreatedAt().getSeconds()).isEqualTo(payment().createdAt().getEpochSecond());
        assertThat(request.getData().getSourceAccountId()).isEqualTo(ACCOUNT_ID.toString());
        assertThat(request.getData().getAmountMinor()).isEqualTo(12345);
        assertThat(request.getData().getCurrency()).isEqualTo("UAH");
        assertThat(request.getData().getTaxes(0).getBudgetCode()).isEqualTo("11010100");
        assertThat(request.getData().getTaxes(0).getAmountMinor()).isEqualTo(12345);
        assertThat(request.getSignedBody()).isEqualTo(evidence.get().getSignedContent());
        assertThat(request.getSigningHash()).isEqualTo(evidence.get().getSigningHash());
        assertThat(request.getSignaturesCount()).isEqualTo(1);
        assertThat(request.getSignatures(0).getSignatureBase64()).isEqualTo(evidence.get().getSignatures(0).getSignatureBase64());
        assertThat(request.getTestSigning()).isFalse();
        assertThat(request.getTestApprovalsCount()).isZero();
        assertThat(request.getData().getDomestic().hasVatIncluded()).isTrue();
        assertThat(request.getData().getDomestic().getVatIncluded()).isFalse();
        assertThat(request.getData().getPurpose()).contains("Оплата", "\r\n");
        assertThat(request.getAllFields().keySet()).noneMatch(field -> field.getName().contains("token"));
    }

    @Test void ambiguousFailuresRetainThePermanentPaymentIdentifierForReconciliation() {
        acceptThenLoseResponse.set(true);
        assertThat(gateway.send(payment())).isEqualTo(BankResult.retry("BANK_CONNECTOR_UNAVAILABLE"));
        var original = payment();
        var recovered = new PaymentSnapshot(original.id(), original.clientId(), original.createdBy(), original.data(),
                original.state(), original.revision() + 3, original.contentHash(), original.authorizationReference(),
                original.bankPaymentId(), original.failureCode(), original.createdAt(), original.updatedAt().plusSeconds(30));
        assertThat(gateway.send(recovered)).isEqualTo(new BankResult(true, "BANK-123", "BANK_ACCEPTED", false));
        assertThat(accepted).hasSize(1);
        assertThat(attempts.get()).isEqualTo(2);
        assertThat(captured.get().getRevision()).isEqualTo(9);
        assertThat(accepted.get(PAYMENT_ID.toString()).getRevision()).isEqualTo(6);
    }

    @Test void lookupRecoversALostAcceptanceWithoutSubmittingOrFetchingSignaturesAgain() {
        acceptThenLoseResponse.set(true);
        var original = payment();
        assertThat(gateway.send(original)).isEqualTo(BankResult.retry("BANK_CONNECTOR_UNAVAILABLE"));
        var submitted = accepted.get(PAYMENT_ID.toString());
        var found = lookup(BankLookupStatus.BANK_LOOKUP_STATUS_ACCEPTED).setBankPaymentId("BANK-123");
        lookupResponse.set(found.build());
        gateway.close();
        gateway = new GrpcBankGateway(properties(1500), (client, request) -> {
            throw new AssertionError("Lookup must not depend on the signing service");
        }, new PaymentTestSigningPolicy(false, new MockEnvironment()));
        assertThat(gateway.lookup(original)).isEqualTo(new BankLookup.Accepted("BANK-123", null));
        assertThat(lookupRequest.get()).isEqualTo(LookupPaymentBankRequest.newBuilder()
                .setPaymentId(submitted.getPaymentId()).setClientId(submitted.getClientId()).setContentHash(submitted.getContentHash()).build());
        var replacement = UUID.fromString("1b1c2d3e-4f50-4a61-8b72-9c83ad94be05");
        lookupResponse.set(found.setUetr(replacement.toString()).build());
        assertThat(gateway.lookup(original)).isEqualTo(new BankLookup.Accepted("BANK-123", replacement));
        assertThat(attempts.get()).isOne();
    }

    @Test void onlyExplicitBoundNonAcceptancePermitsResubmission() {
        var notAccepted = lookup(BankLookupStatus.BANK_LOOKUP_STATUS_NOT_ACCEPTED).build();
        var rejected = lookup(BankLookupStatus.BANK_LOOKUP_STATUS_REJECTED).build();
        var found = lookup(BankLookupStatus.BANK_LOOKUP_STATUS_ACCEPTED).setBankPaymentId("BANK-123").build();
        lookupResponse.set(notAccepted);
        assertThat(gateway.lookup(payment())).isEqualTo(BankLookup.Status.NOT_ACCEPTED);
        lookupResponse.set(rejected);
        assertThat(gateway.lookup(payment())).isEqualTo(BankLookup.Status.REJECTED);
        for (var result : List.of(notAccepted, rejected, found)) {
            for (var mismatch : List.of(result.toBuilder().setClientId(USER_ID.toString()).build(),
                    result.toBuilder().setPaymentId(KEY_ID.toString()).build(),
                    result.toBuilder().setContentHash("b".repeat(64)).build(),
                    result.toBuilder().clearContentHash().build())) {
                lookupResponse.set(mismatch);
                assertThat(gateway.lookup(payment())).as("wrong identity for %s", result.getStatus()).isEqualTo(BankLookup.Status.UNKNOWN);
            }
        }
        assertThat(attempts.get()).isZero();
    }

    @Test void incompleteOrContradictoryLookupsStayUnknown() {
        var found = lookup(BankLookupStatus.BANK_LOOKUP_STATUS_ACCEPTED).setBankPaymentId("BANK-123").build();
        for (var invalid : List.of(LookupPaymentBankResponse.getDefaultInstance(),
                lookup(BankLookupStatus.BANK_LOOKUP_STATUS_UNKNOWN).build(),
                lookup(BankLookupStatus.BANK_LOOKUP_STATUS_UNKNOWN).setStatusValue(777).build(),
                found.toBuilder().clearBankPaymentId().build(),
                found.toBuilder().setBankPaymentId(" BANK-123").build(),
                found.toBuilder().setBankPaymentId("a".repeat(256)).build(),
                found.toBuilder().setUetr("").build(),
                found.toBuilder().setUetr(PAYMENT_ID.toString()).build(),
                lookup(BankLookupStatus.BANK_LOOKUP_STATUS_NOT_ACCEPTED).setBankPaymentId("BANK-123").build(),
                lookup(BankLookupStatus.BANK_LOOKUP_STATUS_NOT_ACCEPTED).setUetr(UUID.randomUUID().toString()).build(),
                lookup(BankLookupStatus.BANK_LOOKUP_STATUS_REJECTED).setBankPaymentId("BANK-123").build(),
                lookup(BankLookupStatus.BANK_LOOKUP_STATUS_REJECTED).setUetr("").build())) {
            lookupResponse.set(invalid);
            assertThat(gateway.lookup(payment())).as("malformed %s", invalid.getStatus()).isEqualTo(BankLookup.Status.UNKNOWN);
        }
        assertThat(attempts.get()).isZero();
    }

    @Test void noLookupTransportErrorProvesNonAcceptance() {
        for (var status : List.of(Status.NOT_FOUND, Status.UNIMPLEMENTED, Status.INVALID_ARGUMENT, Status.FAILED_PRECONDITION,
                Status.PERMISSION_DENIED, Status.UNAUTHENTICATED, Status.UNAVAILABLE, Status.DEADLINE_EXCEEDED)) {
            failure.set(status);
            assertThat(gateway.lookup(payment())).as(status.getCode().name()).isEqualTo(BankLookup.Status.UNKNOWN);
        }
        assertThat(lookupRequest.get()).isNotNull();
        assertThat(attempts.get()).isZero();
    }

    private static LookupPaymentBankResponse.Builder lookup(BankLookupStatus status) {
        return LookupPaymentBankResponse.newBuilder().setPaymentId(PAYMENT_ID.toString()).setClientId(CLIENT_ID.toString())
                .setContentHash(payment().contentHash()).setStatus(status);
    }

    @Test void definitiveAndRetryableConnectorResultsUseGenericCodes() {
        response.set(SubmitPaymentBankResponse.newBuilder().setRetryable(true)
                .setCode("credential=never-forward-this-bank-diagnostic").build());
        assertThat(gateway.send(payment())).isEqualTo(BankResult.retry("BANK_CONNECTOR_RETRYABLE"));
        response.set(SubmitPaymentBankResponse.newBuilder().setRetryable(false)
                .setCode("customer-account-sensitive-diagnostic").build());
        assertThat(gateway.send(payment())).isEqualTo(new BankResult(false, null, "BANK_REJECTED", false));
    }

    @Test void malformedResponsesNeverClaimBankAcceptanceOrDefinitiveRejection() {
        for (var invalid : List.of(
                SubmitPaymentBankResponse.newBuilder().setAccepted(true).build(),
                SubmitPaymentBankResponse.newBuilder().setAccepted(true).setBankPaymentId(" ").build(),
                SubmitPaymentBankResponse.newBuilder().setAccepted(true).setBankPaymentId(" BANK-123").build(),
                SubmitPaymentBankResponse.newBuilder().setAccepted(true).setBankPaymentId("BANK\n123").build(),
                SubmitPaymentBankResponse.newBuilder().setAccepted(true).setBankPaymentId("a".repeat(256)).build(),
                SubmitPaymentBankResponse.newBuilder().setAccepted(true).setBankPaymentId("BANK-123").setRetryable(true).build(),
                SubmitPaymentBankResponse.newBuilder().setBankPaymentId("BANK-123").build(),
                SubmitPaymentBankResponse.newBuilder().setCode("REJECT").setUetr(UUID.randomUUID().toString()).build(),
                SubmitPaymentBankResponse.getDefaultInstance(),
                SubmitPaymentBankResponse.newBuilder().setCode(" ").build(),
                SubmitPaymentBankResponse.newBuilder().setCode("a".repeat(65)).build(),
                SubmitPaymentBankResponse.newBuilder().setCode("REJECT\n123").build())) {
            response.set(invalid);
            assertThat(gateway.send(payment())).isEqualTo(BankResult.retry("INVALID_BANK_CONNECTOR_RESPONSE"));
        }
    }

    @Test void acceptsThePersistableBankIdentifierBoundary() {
        response.set(SubmitPaymentBankResponse.newBuilder().setAccepted(true).setBankPaymentId("a".repeat(255)).build());
        assertThat(gateway.send(payment())).isEqualTo(new BankResult(true, "a".repeat(255), "BANK_ACCEPTED", false));
    }

    @Test void transportAndAuthenticationFailuresRemainRetryableAndHideDiagnostics() {
        for (var status : List.of(Status.UNAVAILABLE, Status.DEADLINE_EXCEEDED, Status.UNAUTHENTICATED,
                Status.PERMISSION_DENIED, Status.INTERNAL, Status.UNKNOWN, Status.RESOURCE_EXHAUSTED)) {
            failure.set(status.withDescription("secret bank diagnostic"));
            assertThat(gateway.send(payment())).isEqualTo(BankResult.retry("BANK_CONNECTOR_UNAVAILABLE"));
        }
        for (var status : List.of(Status.INVALID_ARGUMENT, Status.FAILED_PRECONDITION, Status.OUT_OF_RANGE)) {
            failure.set(status.withDescription("secret bank diagnostic"));
            assertThat(gateway.send(payment())).isEqualTo(new BankResult(false, null, "BANK_REJECTED", false));
        }
    }

    @Test void deadlineBoundsCallsToAnUnresponsiveConnector() {
        neverRespond.set(true);
        gateway.close();
        gateway = gateway(properties(500));
        long started = System.nanoTime();
        assertThat(gateway.send(payment())).isEqualTo(BankResult.retry("BANK_CONNECTOR_UNAVAILABLE"));
        assertThat(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)).isLessThan(3000);
        assertThat(gateway.lookup(payment())).isEqualTo(BankLookup.Status.UNKNOWN);
    }

    @Test void absentConfigurationFailsClosedAndPartialOrInvalidConfigurationFailsStartup() {
        var missing = gateway(new BankProperties(null, null, null, null, 1500));
        assertThat(missing.send(payment())).isEqualTo(BankResult.retry("BANK_CONNECTOR_UNAVAILABLE"));
        assertThat(missing.lookup(payment())).isEqualTo(BankLookup.Status.UNKNOWN);
        assertThatThrownBy(() -> gateway(new BankProperties("localhost:9090", null, null, null, 1500)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> gateway(new BankProperties("localhost:9090", "missing.crt", "missing.key", "missing.ca", 1500)))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> gateway(new BankProperties(null, null, null, null, 0)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> gateway(new BankProperties(null, null, null, null, 60001)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(attempts.get()).isZero();
    }

    @Test void untrustedClientCertificateCannotSubmitAValidInstruction() throws Exception {
        try (var rogue = new TlsTestMaterial()) {
            var rogueClient = rogue.leaf("untrusted-payment-service");
            gateway.close();
            gateway = gateway(new BankProperties("localhost:" + connector.getPort(),
                    rogueClient.certificate().toString(), rogueClient.key().toString(), tls.authority.toString(), 1500));
            assertThat(gateway.send(payment())).isEqualTo(BankResult.retry("BANK_CONNECTOR_UNAVAILABLE"));
            assertThat(attempts.get()).isZero();
        }
    }

    @Test void mismatchedOrMissingEvidenceNeverReachesTheBank() {
        var valid = evidence.get();
        for (var invalid : List.of(
                valid.toBuilder().setRequestId(KEY_ID.toString()).build(),
                valid.toBuilder().setClientId(USER_ID.toString()).build(),
                valid.toBuilder().setResourceType("DOCUMENT").build(),
                valid.toBuilder().setResourceId(KEY_ID.toString()).build(),
                valid.toBuilder().setResourceRevision(0).build(),
                valid.toBuilder().setResourceRevision(7).build(),
                valid.toBuilder().setContentHash("b".repeat(64)).build(),
                valid.toBuilder().setSigningHash("c".repeat(64)).build(),
                valid.toBuilder().clearSignedContent().build(),
                valid.toBuilder().setState("VERIFIED").build(),
                valid.toBuilder().clearSignatures().build(),
                valid.toBuilder().setTestSigning(true).build(),
                valid.toBuilder().setSignatures(0, valid.getSignatures(0).toBuilder().clearVerifiedAt()).build(),
                valid.toBuilder().addSignatures(valid.getSignatures(0)).build(),
                valid.toBuilder().addTestApprovals(TestApproval.newBuilder().setUserId(USER_ID.toString())).build())) {
            evidence.set(invalid);
            assertThat(gateway.send(payment())).isEqualTo(new BankResult(false, null, "INVALID_SIGNING_EVIDENCE", false));
        }
        evidence.set(null);
        assertThat(gateway.send(payment())).isEqualTo(new BankResult(false, null, "INVALID_SIGNING_EVIDENCE", false));
        assertThat(attempts.get()).isZero();
    }

    @Test void hashConsistentButChangedEnvelopeOrPayloadCannotRedirectPayment() throws Exception {
        var valid = evidence.get();
        String body = valid.getSignedContent().toStringUtf8();
        String payload = JsonFormat.printer().print(PaymentWireMapper.data(payment().data()));
        String originalPayload = Base64.getEncoder().encodeToString(payload.getBytes(StandardCharsets.UTF_8));
        var alteredData = PaymentWireMapper.data(payment().data()).toBuilder().setAmountMinor(54321).build();
        String alteredPayload = Base64.getEncoder().encodeToString(JsonFormat.printer().print(alteredData).getBytes(StandardCharsets.UTF_8));
        for (String altered : List.of(
                body.replace(CLIENT_ID.toString(), USER_ID.toString()),
                body.replace("\"resourceType\" : \"PAYMENT\"", "\"resourceType\" : \"DOCUMENT\""),
                body.replace(PAYMENT_ID.toString(), KEY_ID.toString()),
                body.replace("\"resourceRevision\" : 3", "\"resourceRevision\" : 4"),
                body.replace("a".repeat(64), "b".repeat(64)),
                body.replace(originalPayload, alteredPayload),
                body.replace("\"schema\" : \"obs-esign-envelope-v1\"", "\"schema\" : \"obs-esign-envelope-v2\""),
                body.replace("\"clientId\" :", "\"clientId\" : \"duplicate\", \"clientId\" :"),
                body + "{}")) {
            byte[] bytes = altered.getBytes(StandardCharsets.UTF_8);
            evidence.set(valid.toBuilder().setSignedContent(ByteString.copyFrom(bytes)).setSigningHash(sha256(bytes)).build());
            assertThat(gateway.send(payment())).isEqualTo(new BankResult(false, null, "INVALID_SIGNING_EVIDENCE", false));
        }
        assertThat(attempts.get()).isZero();
    }

    private static final String SESSION = "7a1c2d3e-4f50-4a61-8b72-9c83ad94be05", FIRST = "00000000-0000-4000-8000-000000000001", SECOND = "00000000-0000-4000-8000-000000000002";
    private static VerifiedSignature forGroup(AuthorizationEvidence base, String group, String namedGroup) {
        String payload = String.join("\n", "obs-signature-matrix-v1", base.getClientId(), SESSION, "4", "PAYMENT", base.getResourceId(), "3",
                base.getContentHash(), namedGroup, USER_ID.toString());
        String body = base.getSignedContent().toStringUtf8().replace("envelope-v1", "envelope-v2").replace("\n}\n",
                ", \"matrixPayloadBase64\" : \"" + Base64.getEncoder().encodeToString(payload.getBytes(StandardCharsets.UTF_8)) + "\"}");
        return base.getSignatures(0).toBuilder().setGroupId(group).setSignedContent(ByteString.copyFromUtf8(body)).build();
    }

    @Test void onePersonMaySignForSeveralMatrixGroupsAndEverySignatureKeepsItsOwnBody() {
        var base = evidence.get();
        var matrix = base.toBuilder().setMatrixSessionId(SESSION).setMatrixRevision(4).clearSignatures()
                .addSignatures(forGroup(base, FIRST, FIRST)).addSignatures(forGroup(base, SECOND, SECOND)).build();
        evidence.set(matrix);
        assertThat(gateway.send(payment()).accepted()).isTrue();
        assertThat(captured.get().getSignaturesList()).extracting(s -> s.getGroupId()).containsExactly(FIRST, SECOND);
        assertThat(captured.get().getSignatures(1).getSignedBody()).isEqualTo(matrix.getSignatures(1).getSignedContent());
        int sent = attempts.get();
        var changedAmount = matrix.getSignatures(0).toBuilder().setSignedContent(ByteString.copyFromUtf8(
                matrix.getSignatures(0).getSignedContent().toStringUtf8().replace("\"resourceRevision\" : 3", "\"resourceRevision\" : 2"))).build();
        for (var invalid : List.of(
                matrix.toBuilder().setSignatures(1, matrix.getSignatures(0)).build(),
                matrix.toBuilder().setSignatures(1, forGroup(base, SECOND, FIRST)).build(),
                matrix.toBuilder().setSignatures(0, changedAmount).build(),
                matrix.toBuilder().setSignatures(0, base.getSignatures(0)).build(),
                matrix.toBuilder().clearMatrixSessionId().build(),
                matrix.toBuilder().setMatrixRevision(5).build())) {
            evidence.set(invalid);
            assertThat(gateway.send(payment())).isEqualTo(new BankResult(false, null, "INVALID_SIGNING_EVIDENCE", false));
        }
        assertThat(attempts.get()).isEqualTo(sent);
    }

    @Test void scheduledPaymentIsSentOnlyWhenItFollowsFromTheSignedOrder() throws Exception {
        var schedule = new ua.obs.payment.domain.StandingOrderSchedule(ua.obs.payment.domain.StandingOrderSchedule.Cadence.MONTHLY, 1, LocalDate.of(2026, 10, 3), LocalDate.of(2027, 10, 3), ua.obs.payment.domain.StandingOrderSchedule.NonWorkingDay.NEXT);
        var template = payment().data();
        var data = new ua.obs.payment.domain.StandingOrderData(new PaymentData(template.type(), ACCOUNT_ID, null, "RENT", null, null, 12345L, "UAH", "Оренда за {period}", template.beneficiary(), template.taxes(), null, null, null, null, template.domestic()), schedule);
        var order = UUID.fromString("01900000-0000-7000-8000-0000000000aa"); String hash = "d".repeat(64);
        var mandate = new ua.obs.payment.domain.StandingOrderMandate(order, 9, hash, 2, LocalDate.of(2026, 11, 3), data);
        java.util.function.Function<PaymentData, PaymentSnapshot> scheduled = value -> new PaymentSnapshot(PAYMENT_ID, CLIENT_ID, USER_ID, value, PaymentState.SENDING, 4, "a".repeat(64), "esign:" + REQUEST_ID, null, null, payment().createdAt(), payment().updatedAt());
        String payload = Base64.getEncoder().encodeToString(JsonFormat.printer().print(ua.obs.payment.transport.StandingOrderWireMapper.data(data)).getBytes(StandardCharsets.UTF_8));
        String original = evidence.get().getSignedContent().toStringUtf8();
        String body = original.replaceAll("\"payloadBase64\" : \"[^\"]*\"", java.util.regex.Matcher.quoteReplacement("\"payloadBase64\" : \"" + payload + "\""))
                .replace("\"resourceType\" : \"PAYMENT\"", "\"resourceType\" : \"STANDING_ORDER\"").replace(PAYMENT_ID.toString(), order.toString()).replace("a".repeat(64), hash);
        var signed = evidence.get().toBuilder().setResourceType("STANDING_ORDER").setResourceId(order.toString()).setContentHash(hash)
                .setSignedContent(ByteString.copyFromUtf8(body)).setSigningHash(sha256(body.getBytes(StandardCharsets.UTF_8))).build();
        evidence.set(signed);
        var second = data.payment(2, LocalDate.of(2026, 11, 3));
        assertThat(gateway.send(scheduled.apply(second), mandate).accepted()).isTrue();
        assertThat(captured.get().getStandingOrder().getNumber()).isEqualTo(2); assertThat(captured.get().getStandingOrder().getStandingOrderId()).isEqualTo(order.toString());
        int sent = attempts.get(); var refused = new BankResult(false, null, "INVALID_SIGNING_EVIDENCE", false);
        var more = new PaymentData(second.type(), ACCOUNT_ID, null, second.documentNumber(), second.documentDate(), second.valueDate(), 99999L, "UAH", second.purpose(), second.beneficiary(), second.taxes(), null, null, null, null, second.domestic());
        assertThat(gateway.send(scheduled.apply(more), mandate)).isEqualTo(refused);
        assertThat(gateway.send(scheduled.apply(data.payment(3, LocalDate.of(2026, 11, 3))), mandate)).isEqualTo(refused);
        assertThat(gateway.send(scheduled.apply(data.payment(2, LocalDate.of(2026, 10, 1))), mandate)).isEqualTo(refused);
        assertThat(gateway.send(scheduled.apply(data.payment(99, LocalDate.of(2034, 12, 3))), new ua.obs.payment.domain.StandingOrderMandate(order, 9, hash, 99, LocalDate.of(2034, 12, 3), data))).isEqualTo(refused);
        assertThat(gateway.send(scheduled.apply(second))).isEqualTo(refused);
        assertThat(attempts.get()).isEqualTo(sent);
    }

    @Test void committedAuthorizationIntentCanRaceTheEvidenceAcknowledgement() {
        evidence.set(evidence.get().toBuilder().setState("AUTHORIZING").build());
        assertThat(gateway.send(payment())).isEqualTo(new BankResult(true, "BANK-123", "BANK_ACCEPTED", false));
    }

    @Test void testEvidenceIsExplicitAndCannotBecomeARealSignature() throws Exception {
        var original = payment();
        var testPayment = new PaymentSnapshot(original.id(), original.clientId(), original.createdBy(), original.data(),
                original.state(), original.revision(), original.contentHash(), "esign-test:" + REQUEST_ID,
                original.bankPaymentId(), original.failureCode(), original.createdAt(), original.updatedAt());
        byte[] testBody = evidence.get().getSignedContent().toStringUtf8()
                .replace("\n}", ",\n  \"signingMode\" : \"TEST\"\n}").getBytes(StandardCharsets.UTF_8);
        var testEvidence = evidence.get().toBuilder().setTestSigning(true).setState("TEST_AUTHORIZED")
                .setSignedContent(ByteString.copyFrom(testBody)).setSigningHash(sha256(testBody))
                .clearSignatures().addTestApprovals(TestApproval.newBuilder().setUserId(USER_ID.toString())
                        .setApprovedAt(Timestamp.newBuilder().setSeconds(original.createdAt().getEpochSecond()))).build();
        evidence.set(testEvidence);
        assertThat(gateway.send(testPayment)).isEqualTo(new BankResult(false, null, "TEST_SIGNING_DISABLED", false));
        assertThat(attempts.get()).isZero();
        var environment = new MockEnvironment(); environment.setActiveProfiles("test");
        gateway.close();
        gateway = new GrpcBankGateway(properties(1500), (client, request) -> evidence.get(),
                new PaymentTestSigningPolicy(true, environment));
        assertThat(gateway.send(testPayment)).isEqualTo(new BankResult(true, "BANK-123", "BANK_ACCEPTED", false));
        assertThat(captured.get().getTestSigning()).isTrue();
        assertThat(captured.get().getSignaturesCount()).isZero();
        assertThat(captured.get().getTestApprovalsCount()).isEqualTo(1);
        assertThat(captured.get().getSignedBody()).isEqualTo(testEvidence.getSignedContent());
        int sent = attempts.get();
        evidence.set(testEvidence.toBuilder().setState("AUTHORIZED").build());
        assertThat(gateway.send(testPayment)).isEqualTo(new BankResult(false, null, "INVALID_SIGNING_EVIDENCE", false));
        evidence.set(testEvidence.toBuilder().addSignatures(VerifiedSignature.getDefaultInstance()).build());
        assertThat(gateway.send(testPayment)).isEqualTo(new BankResult(false, null, "INVALID_SIGNING_EVIDENCE", false));
        // The TEST tag is part of signed bytes as well as the reference and evidence contract.
        byte[] unmarked = evidence(payment()).getSignedContent().toByteArray();
        evidence.set(testEvidence.toBuilder().setSignedContent(ByteString.copyFrom(unmarked)).setSigningHash(sha256(unmarked)).build());
        assertThat(gateway.send(testPayment)).isEqualTo(new BankResult(false, null, "INVALID_SIGNING_EVIDENCE", false));
        byte[] wrongMode = new String(testBody, StandardCharsets.UTF_8).replace("\"TEST\"", "\"REAL\"").getBytes(StandardCharsets.UTF_8);
        evidence.set(testEvidence.toBuilder().setSignedContent(ByteString.copyFrom(wrongMode)).setSigningHash(sha256(wrongMode)).build());
        assertThat(gateway.send(testPayment)).isEqualTo(new BankResult(false, null, "INVALID_SIGNING_EVIDENCE", false));
        evidence.set(evidence(payment()).toBuilder().setSignedContent(ByteString.copyFrom(testBody)).setSigningHash(sha256(testBody)).build());
        assertThat(gateway.send(payment())).isEqualTo(new BankResult(false, null, "INVALID_SIGNING_EVIDENCE", false));
        assertThat(attempts.get()).isEqualTo(sent);
    }

    @Test void evidenceDependencyFailuresRemainRetryableWithoutCallingTheBank() {
        gateway.close();
        gateway = new GrpcBankGateway(properties(1500), (client, request) -> {
            throw new PaymentProblem(503, "SIGNING_EVIDENCE_UNAVAILABLE");
        }, new PaymentTestSigningPolicy(false, new MockEnvironment()));
        assertThat(gateway.send(payment())).isEqualTo(BankResult.retry("SIGNING_EVIDENCE_UNAVAILABLE"));
        assertThat(attempts.get()).isZero();
    }

    @Test void unsupportedAuthorizationReferencesDoNotCallEvidenceOrBank() {
        var original = payment();
        for (String reference : List.of("legacy-reference", "esign:" + "not-a-uuid", "esign:" + REQUEST_ID + "extra")) {
            var invalid = new PaymentSnapshot(original.id(), original.clientId(), original.createdBy(), original.data(),
                    original.state(), original.revision(), original.contentHash(), reference,
                    null, null, original.createdAt(), original.updatedAt());
            assertThat(gateway.send(invalid)).isEqualTo(new BankResult(false, null, "INVALID_SIGNING_EVIDENCE", false));
        }
        assertThat(attempts.get()).isZero();
    }

    private GrpcBankGateway gateway(BankProperties properties) {
        return new GrpcBankGateway(properties, (clientId, requestId) -> {
            assertThat(clientId).isEqualTo(CLIENT_ID);
            assertThat(requestId).isEqualTo(REQUEST_ID);
            return evidence.get();
        }, new PaymentTestSigningPolicy(false, new MockEnvironment()));
    }

    private static AuthorizationEvidence evidence(PaymentSnapshot payment) throws Exception {
        String payload = JsonFormat.printer().print(PaymentWireMapper.data(payment.data()));
        String body = "{\n  \"schema\" : \"obs-esign-envelope-v1\",\n  \"clientId\" : \"" + payment.clientId()
                + "\", \"resourceType\" : \"PAYMENT\",\n  \"resourceId\" : \"" + payment.id()
                + "\", \"resourceRevision\" : 3,\n  \"contentHash\" : \"" + payment.contentHash()
                + "\",\n  \"payloadBase64\" : \"" + Base64.getEncoder().encodeToString(payload.getBytes(StandardCharsets.UTF_8)) + "\"\n}\n";
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        return AuthorizationEvidence.newBuilder().setRequestId(REQUEST_ID.toString()).setClientId(payment.clientId().toString())
                .setResourceType("PAYMENT").setResourceId(payment.id().toString()).setResourceRevision(3)
                .setContentHash(payment.contentHash()).setSigningHash(sha256(bytes)).setState("AUTHORIZED")
                .setSignedContent(ByteString.copyFrom(bytes)).addSignatures(VerifiedSignature.newBuilder()
                        .setUserId(USER_ID.toString()).setKeyId(KEY_ID.toString())
                        .setCertificateBase64(Base64.getEncoder().encodeToString(new byte[] {1, 2, 3}))
                        .setSignatureBase64(Base64.getEncoder().encodeToString(new byte[] {4, 5, 6}))
                        .setVerifiedAt(Timestamp.newBuilder().setSeconds(payment.createdAt().getEpochSecond()))).build();
    }

    private static String sha256(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }

    private BankProperties properties(long deadline) {
        return new BankProperties("localhost:" + connector.getPort(), clientCertificate.certificate().toString(),
                clientCertificate.key().toString(), tls.authority.toString(), deadline);
    }

    private static PaymentSnapshot payment() {
        var data = new PaymentData(PaymentType.DOMESTIC, ACCOUNT_ID, null, "PAY-123",
                LocalDate.of(2026, 10, 8), LocalDate.of(2026, 10, 8), 12345L, "UAH", "Оплата №123\r\nБез ПДВ",
                new Party("UA713223130000026000999010090", "Beneficiary", "12345678", "322313", "Bank", "804", null),
                List.of(new TaxInfo("101", "Tax", 12345L, null, null, "UA713223130000026000999010090", "11010100")),
                null, null, null, null,
                new DomesticDetails(PaymentCategory.BUDGET, TransferPriority.STANDARD, "980", false, 0, 0L));
        Instant created = Instant.parse("2026-10-08T08:00:00Z");
        return new PaymentSnapshot(PAYMENT_ID, CLIENT_ID, USER_ID, data, PaymentState.SENDING, 6,
                "a".repeat(64), "esign:" + REQUEST_ID, null, null, created, created);
    }
}
