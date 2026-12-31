package ua.obs.payment.integration.antifraud;

import com.google.protobuf.Timestamp;
import io.grpc.ManagedChannel;
import io.grpc.StatusRuntimeException;
import io.grpc.netty.GrpcSslContexts;
import io.grpc.netty.NettyChannelBuilder;
import jakarta.annotation.PreDestroy;
import java.io.File;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import ua.obs.payment.domain.PaymentProblem;
import ua.obs.payment.domain.PaymentSnapshot;
import ua.obs.payment.domain.PaymentData;
import ua.obs.payment.integration.antifraudwire.*;

/** Fails closed: an unknown status, an error or a missing configuration never lets a payment through. */
@Component
public final class GrpcPaymentRisk implements PaymentRisk {
    private static final Logger log = LoggerFactory.getLogger(GrpcPaymentRisk.class);
    private final ManagedChannel channel;
    private final long deadlineMs;

    public GrpcPaymentRisk(AntiFraudProperties properties) {
        deadlineMs = properties.deadlineMs();
        if (!properties.configured()) {
            log.warn("payment.anti-fraud is not configured: payments cannot be submitted");
            channel = null; return;
        }
        try {
            channel = NettyChannelBuilder.forTarget(properties.address()).sslContext(GrpcSslContexts.forClient().trustManager(new File(properties.ca()))
                    .keyManager(new File(properties.certificate()), new File(properties.privateKey())).build()).build();
        } catch (Exception invalid) { throw new IllegalStateException("Invalid anti-fraud mTLS configuration", invalid); }
    }

    @Override public Assessment assess(Submission submission) {
        var data = submission.data();
        var request = AssessPaymentRiskRequest.newBuilder().setIdempotencyKey("payment:" + submission.paymentId() + ":" + submission.revision())
                .setClientId(submission.clientId().toString()).setUserId(submission.userId().toString())
                .setPaymentId(submission.paymentId().toString()).setPaymentRevision(submission.revision()).setContentHash(submission.contentHash())
                .setRequestedAt(Timestamp.newBuilder().setSeconds(submission.requestedAt().getEpochSecond()).setNanos(submission.requestedAt().getNano()))
                .setAmountMinor(data.amountMinor())
                // Payments signed before the conversion keep a numeric code in their signed content.
                .setCurrency(ua.obs.payment.domain.PaymentRules.alphabeticCurrency(data.currency())).setPaymentType(data.type().name());
        beneficiary(data, request::setBeneficiaryAccount, request::setBeneficiaryTaxId);
        return call(submission.paymentId(), submission.revision(), stub -> stub.assessPaymentRisk(request.build()));
    }

    private static void beneficiary(PaymentData data, java.util.function.Consumer<String> accountField,
                                    java.util.function.Consumer<String> taxField) {
        if (data.destinationAccountId() == null && data.beneficiary() != null) {
            var account = data.beneficiary().account(); var taxId = data.beneficiary().taxId();
            if (account != null && account.matches("[A-Z0-9]{5,34}")) accountField.accept(account);
            if (taxId != null && taxId.matches("[0-9]{8,10}")) taxField.accept(taxId);
        }
    }

    @Override public boolean permitsDispatch(PaymentSnapshot payment, UUID assessmentId) {
        if (channel == null) throw unavailable();
        var request = CheckPaymentDispatchRequest.newBuilder().setClientId(payment.clientId().toString())
                .setPaymentId(payment.id().toString()).setContentHash(payment.contentHash());
        if (assessmentId != null) request.setAssessmentId(assessmentId.toString());
        beneficiary(payment.data(), request::setBeneficiaryAccount, request::setBeneficiaryTaxId);
        try {
            var answer = PaymentRiskServiceGrpc.newBlockingStub(channel).withDeadlineAfter(deadlineMs, TimeUnit.MILLISECONDS)
                    .checkPaymentDispatch(request.build());
            var id = UUID.fromString(answer.getAssessmentId());
            if (!id.toString().equals(answer.getAssessmentId()) || (assessmentId != null && !assessmentId.equals(id))
                    || !request.getClientId().equals(answer.getClientId()) || !request.getPaymentId().equals(answer.getPaymentId())
                    || !request.getContentHash().equals(answer.getContentHash()) || !answer.hasCheckedAt()
                    || !com.google.protobuf.util.Timestamps.isValid(answer.getCheckedAt())) throw unavailable();
            var checked = Instant.ofEpochSecond(answer.getCheckedAt().getSeconds(), answer.getCheckedAt().getNanos());
            var now = Instant.now();
            if (checked.isBefore(now.minusSeconds(30)) || checked.isAfter(now.plusSeconds(5))) throw unavailable();
            return answer.getAllowed();
        } catch (StatusRuntimeException | IllegalArgumentException invalid) {
            throw unavailable();
        }
    }
    @Override public Assessment current(UUID paymentId, UUID assessmentId) {
        var result = call(paymentId, null, stub -> stub.getPaymentRiskAssessment(GetPaymentRiskAssessmentRequest.newBuilder()
                .setAssessmentId(assessmentId.toString()).build()));
        if (!result.id().equals(assessmentId)) throw unavailable();
        return result;
    }

    private Assessment call(UUID paymentId, Long revision, Function<PaymentRiskServiceGrpc.PaymentRiskServiceBlockingStub, PaymentRiskAssessment> operation) {
        if (channel == null) throw unavailable();
        try {
            var value = operation.apply(PaymentRiskServiceGrpc.newBlockingStub(channel).withDeadlineAfter(deadlineMs, TimeUnit.MILLISECONDS));
            if (!value.getPaymentId().equals(paymentId.toString()) || revision != null && value.getPaymentRevision() != revision) throw unavailable();
            var status = switch (value.getStatus()) {
                case PAYMENT_RISK_STATUS_CLEARED -> PaymentRisk.Status.CLEARED;
                case PAYMENT_RISK_STATUS_PENDING_REVIEW -> PaymentRisk.Status.PENDING_REVIEW;
                case PAYMENT_RISK_STATUS_RELEASED -> PaymentRisk.Status.RELEASED;
                case PAYMENT_RISK_STATUS_REJECTED -> PaymentRisk.Status.REJECTED;
                case PAYMENT_RISK_STATUS_EXPIRED -> PaymentRisk.Status.EXPIRED;
                case PAYMENT_RISK_STATUS_UNSPECIFIED, UNRECOGNIZED -> throw unavailable();
            };
            return new Assessment(UUID.fromString(value.getAssessmentId()), status);
        } catch (StatusRuntimeException failure) {
            log.warn("Anti-fraud gave no decision: {}", failure.getStatus().getCode());
            // Someone else already submitted this revision and only their retry can be answered.
            if (failure.getStatus().getCode() == io.grpc.Status.Code.ALREADY_EXISTS) throw new PaymentProblem(409, "PAYMENT_SUBMISSION_CONFLICT");
            throw unavailable();
        } catch (IllegalArgumentException invalid) { throw unavailable(); }
    }
    private static PaymentProblem unavailable() { return new PaymentProblem(503, "SECURITY_REVIEW_UNAVAILABLE"); }
    @PreDestroy public void close() { if (channel != null) channel.shutdownNow(); }
}
