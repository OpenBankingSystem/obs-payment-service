package ua.obs.payment.integration.bank;

import com.google.protobuf.Timestamp;
import io.grpc.ManagedChannel;
import io.grpc.StatusRuntimeException;
import io.grpc.netty.GrpcSslContexts;
import io.grpc.netty.NettyChannelBuilder;
import jakarta.annotation.PreDestroy;
import java.io.File;
import java.util.concurrent.TimeUnit;
import org.springframework.stereotype.Component;
import ua.obs.payment.domain.PaymentSnapshot;
import ua.obs.payment.domain.PaymentProblem;
import ua.obs.payment.domain.PaymentTestSigningPolicy;
import ua.obs.payment.integration.BankGateway;
import ua.obs.payment.integration.BankResult;
import ua.obs.payment.integration.esign.AuthorizationEvidenceReader;
import ua.obs.payment.integration.bankwire.PaymentBankConnectorGrpc;
import ua.obs.payment.integration.bankwire.SubmitPaymentBankRequest;
import ua.obs.payment.integration.bankwire.SubmitPaymentBankResponse;
import ua.obs.payment.transport.PaymentWireMapper;

/** Real mTLS bank-connector client. The connector owns bank-specific protocols and deduplication. */
@Component
public final class GrpcBankGateway implements BankGateway {
    private static final String UUID_V4 = "[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}";
    private final long deadlineMs;
    private final AuthorizationEvidenceReader evidenceReader;
    private final PaymentTestSigningPolicy testSigning;
    private ManagedChannel channel;

    public GrpcBankGateway(BankProperties properties, AuthorizationEvidenceReader evidenceReader,
                           PaymentTestSigningPolicy testSigning) {
        this.evidenceReader = java.util.Objects.requireNonNull(evidenceReader);
        this.testSigning = java.util.Objects.requireNonNull(testSigning);
        deadlineMs = properties.deadlineMs();
        if (deadlineMs < 100 || deadlineMs > 60_000) {
            throw new IllegalArgumentException("payment.bank.deadline-ms must be between 100 and 60000");
        }
        boolean configured = present(properties.address()) || present(properties.certificate())
                || present(properties.privateKey()) || present(properties.ca());
        if (!configured) return;
        if (!present(properties.address()) || !present(properties.certificate())
                || !present(properties.privateKey()) || !present(properties.ca())) {
            throw new IllegalArgumentException("Configure bank connector address and all mTLS material together");
        }
        try {
            var tls = GrpcSslContexts.forClient().trustManager(new File(properties.ca()))
                    .keyManager(new File(properties.certificate()), new File(properties.privateKey())).build();
            channel = NettyChannelBuilder.forTarget(properties.address()).sslContext(tls)
                    .maxInboundMessageSize(8192).disableRetry().build();
        } catch (Exception exception) {
            close();
            throw new IllegalStateException("Invalid bank connector mTLS configuration", exception);
        }
    }

    @Override
    public BankResult send(PaymentSnapshot payment, ua.obs.payment.domain.StandingOrderMandate mandate) {
        final BankSigningEvidence.Reference reference;
        try { reference = BankSigningEvidence.reference(payment.authorizationReference(), testSigning); }
        catch (PaymentProblem problem) { return new BankResult(false, null, problem.code(), false); }
        if (channel == null) return BankResult.retry("BANK_CONNECTOR_UNAVAILABLE");
        var createdAt = payment.createdAt();
        var builder = SubmitPaymentBankRequest.newBuilder()
                .setPaymentId(payment.id().toString()).setClientId(payment.clientId().toString())
                .setRevision(payment.revision()).setContentHash(payment.contentHash())
                .setAuthorizationReference(payment.authorizationReference())
                .setData(PaymentWireMapper.data(payment.data()))
                .setCreatedAt(Timestamp.newBuilder().setSeconds(createdAt.getEpochSecond()).setNanos(createdAt.getNano()));
        if (payment.uetr() != null) builder.setUetr(payment.uetr().toString());
        final SubmitPaymentBankRequest request;
        try {
            var evidence = evidenceReader.read(payment.clientId(), reference.requestId());
            request = BankSigningEvidence.bind(payment, mandate, reference, evidence, testSigning, builder).build();
        } catch (PaymentProblem problem) {
            return problem.httpStatus() >= 500 ? BankResult.retry("SIGNING_EVIDENCE_UNAVAILABLE")
                    : new BankResult(false, null, problem.code(), false);
        }
        try {
            var response = PaymentBankConnectorGrpc.newBlockingStub(channel)
                    .withDeadlineAfter(deadlineMs, TimeUnit.MILLISECONDS).submitPaymentBank(request);
            return result(response);
        } catch (StatusRuntimeException exception) {
            return switch (exception.getStatus().getCode()) {
                case INVALID_ARGUMENT, FAILED_PRECONDITION, OUT_OF_RANGE ->
                        new BankResult(false, null, "BANK_REJECTED", false);
                // A deadline, lost connection or authentication incident never proves non-acceptance.
                default -> BankResult.retry("BANK_CONNECTOR_UNAVAILABLE");
            };
        }
    }

    private static BankResult result(SubmitPaymentBankResponse response) {
        String bankId = response.getBankPaymentId();
        if (response.getAccepted()) {
            if (response.getRetryable() || bankId.isBlank() || bankId.length() > 255
                    || bankId.chars().anyMatch(Character::isISOControl) || !bankId.equals(bankId.strip())) {
                return BankResult.retry("INVALID_BANK_CONNECTOR_RESPONSE");
            }
            java.util.UUID uetr = null;
            if (response.hasUetr()) {
                if (!response.getUetr().matches(UUID_V4)) return BankResult.retry("INVALID_BANK_CONNECTOR_RESPONSE");
                uetr = java.util.UUID.fromString(response.getUetr());
            }
            return new BankResult(true, bankId, "BANK_ACCEPTED", false, uetr);
        }
        if (!bankId.isEmpty()) return BankResult.retry("INVALID_BANK_CONNECTOR_RESPONSE");
        if (response.getRetryable()) return BankResult.retry("BANK_CONNECTOR_RETRYABLE");
        // An empty/default response must never terminate an instruction as a definitive rejection.
        String code = response.getCode();
        if (code.isBlank() || code.length() > 64 || code.chars().anyMatch(Character::isISOControl)) {
            return BankResult.retry("INVALID_BANK_CONNECTOR_RESPONSE");
        }
        return new BankResult(false, null, "BANK_REJECTED", false);
    }

    private static boolean present(String value) { return value != null && !value.isBlank(); }

    @PreDestroy
    public void close() {
        if (channel != null) channel.shutdownNow();
    }
}
