package ua.obs.payment.integration.antifraud;

import static org.assertj.core.api.Assertions.*;

import com.google.protobuf.Timestamp;
import io.grpc.Status;
import io.grpc.netty.*;
import io.grpc.stub.StreamObserver;
import io.netty.handler.ssl.ClientAuth;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import ua.obs.payment.domain.*;
import ua.obs.payment.integration.antifraudwire.*;
import ua.obs.payment.testsupport.TlsTestMaterial;

class GrpcPaymentRiskTest {
    private static final UUID CLIENT = UUID.randomUUID(), PAYMENT = UUID.randomUUID(), ASSESSMENT = UUID.randomUUID();
    private final AtomicReference<Object> answer = new AtomicReference<>();
    private final AtomicReference<AssessPaymentRiskRequest> received = new AtomicReference<>();
    private final AtomicReference<CheckPaymentDispatchRequest> dispatch = new AtomicReference<>();

    private void withService(Consumer<GrpcPaymentRisk> assertions) throws Exception {
        try (var tls = new TlsTestMaterial()) {
            var server = tls.leaf("server"); var client = tls.leaf("client");
            var fraud = NettyServerBuilder.forPort(0).sslContext(GrpcSslContexts.forServer(server.certificate().toFile(), server.key().toFile())
                    .trustManager(tls.authority.toFile()).clientAuth(ClientAuth.REQUIRE).build()).addService(new PaymentRiskServiceGrpc.PaymentRiskServiceImplBase() {
                @Override public void assessPaymentRisk(AssessPaymentRiskRequest request, StreamObserver<PaymentRiskAssessment> observer) {
                    received.set(request); reply(observer, PaymentRiskAssessment.class);
                }
                @Override public void getPaymentRiskAssessment(GetPaymentRiskAssessmentRequest request, StreamObserver<PaymentRiskAssessment> observer) {
                    reply(observer, PaymentRiskAssessment.class);
                }
                @Override public void checkPaymentDispatch(CheckPaymentDispatchRequest request, StreamObserver<PaymentDispatchDecision> observer) {
                    dispatch.set(request); reply(observer, PaymentDispatchDecision.class);
                }
                private <T> void reply(StreamObserver<T> observer, Class<T> type) {
                    var result = answer.get();
                    if (result instanceof Status failure) observer.onError(failure.asRuntimeException());
                    else { observer.onNext(type.cast(result)); observer.onCompleted(); }
                }
            }).build().start();
            var risk = new GrpcPaymentRisk(new AntiFraudProperties("localhost:" + fraud.getPort(), client.certificate().toString(), client.key().toString(), tls.authority.toString(), 5000));
            try { assertions.accept(risk); } finally { risk.close(); fraud.shutdownNow(); }
        }
    }

    @Test void describesThePaymentAndTreatsEveryUnknownAnswerAsNoDecision() throws Exception {
        withService(risk -> {
            answer.set(value(PaymentRiskStatus.PAYMENT_RISK_STATUS_PENDING_REVIEW).build());
            assertThat(risk.assess(submission(null))).isEqualTo(new PaymentRisk.Assessment(ASSESSMENT, PaymentRisk.Status.PENDING_REVIEW));
            assertThat(received.get().getIdempotencyKey()).isEqualTo("payment:" + PAYMENT + ":3");
            assertThat(received.get().getBeneficiaryAccount()).isEqualTo("UA713223130000026000999010090");
            assertThat(received.get().getBeneficiaryTaxId()).isEqualTo("12345678");
            assertThat(received.get().getCurrency()).isEqualTo("UAH");
            // Signed before numeric codes were converted: anti-fraud must still see one currency.
            risk.assess(submission(null, "980"));
            assertThat(received.get().getCurrency()).isEqualTo("UAH");
            risk.assess(submission(UUID.randomUUID()));
            assertThat(received.get().getBeneficiaryAccount()).as("own account").isEmpty();
            assertThat(risk.current(PAYMENT, ASSESSMENT).status().allowed()).isFalse();
            for (var unknown : List.of(value(PaymentRiskStatus.PAYMENT_RISK_STATUS_UNSPECIFIED).build(),
                    value(PaymentRiskStatus.PAYMENT_RISK_STATUS_CLEARED).setStatusValue(777).build(),
                    value(PaymentRiskStatus.PAYMENT_RISK_STATUS_CLEARED).setPaymentId(CLIENT.toString()).build(),
                    value(PaymentRiskStatus.PAYMENT_RISK_STATUS_CLEARED).setPaymentRevision(2).build(),
                    value(PaymentRiskStatus.PAYMENT_RISK_STATUS_CLEARED).setAssessmentId("x").build(),
                    Status.UNAVAILABLE, Status.PERMISSION_DENIED, Status.INVALID_ARGUMENT)) {
                answer.set(unknown);
                assertThatThrownBy(() -> risk.assess(submission(null))).hasMessage("SECURITY_REVIEW_UNAVAILABLE");
            }
            answer.set(value(PaymentRiskStatus.PAYMENT_RISK_STATUS_RELEASED).setAssessmentId(CLIENT.toString()).build());
            assertThatThrownBy(() -> risk.current(PAYMENT, ASSESSMENT)).hasMessage("SECURITY_REVIEW_UNAVAILABLE");
            answer.set(Status.ALREADY_EXISTS);
            assertThatThrownBy(() -> risk.assess(submission(null))).hasMessage("PAYMENT_SUBMISSION_CONFLICT");
        });
    }

    @Test void checksTheSignedContentAndLiveBeneficiaryBlocksEveryTime() throws Exception {
        withService(risk -> {
            var payment = payment(null);
            answer.set(decision().build());
            assertThat(risk.permitsDispatch(payment, ASSESSMENT)).isTrue();
            assertThat(dispatch.get()).isEqualTo(CheckPaymentDispatchRequest.newBuilder()
                    .setClientId(CLIENT.toString()).setPaymentId(PAYMENT.toString()).setContentHash(payment.contentHash())
                    .setAssessmentId(ASSESSMENT.toString()).setBeneficiaryAccount(payment.data().beneficiary().account())
                    .setBeneficiaryTaxId(payment.data().beneficiary().taxId()).build());
            answer.set(decision().setAllowed(false).build());
            assertThat(risk.permitsDispatch(payment, ASSESSMENT)).as("positive decisions cannot be cached").isFalse();
            answer.set(decision().build());
            assertThat(risk.permitsDispatch(payment(UUID.randomUUID()), null)).as("legacy own-account transfer").isTrue();
            assertThat(dispatch.get().getAssessmentId()).isEmpty();
            assertThat(dispatch.get().getBeneficiaryAccount()).isEmpty();
            assertThat(dispatch.get().getBeneficiaryTaxId()).isEmpty();
            assertThat(received.get()).as("dispatch must never create a new assessment").isNull();
        });
    }

    @Test void requiresAFreshDecisionForThisPaymentClientContentAndAssessment() throws Exception {
        withService(risk -> {
            var now = Instant.now();
            for (var invalid : List.of(PaymentDispatchDecision.getDefaultInstance(),
                    decision().setClientId(PAYMENT.toString()).build(),
                    decision().setPaymentId(CLIENT.toString()).build(),
                    decision().setContentHash("b".repeat(64)).build(),
                    decision().setAssessmentId(CLIENT.toString()).build(),
                    decision().setAllowed(false).clearContentHash().build(),
                    decision().clearCheckedAt().build(),
                    decision().setCheckedAt(time(now.minusSeconds(31))).build(),
                    decision().setCheckedAt(time(now.plusSeconds(60))).build(),
                    decision().setCheckedAt(time(now).toBuilder().setNanos(1_000_000_000)).build())) {
                answer.set(invalid);
                assertUnavailable(risk, ASSESSMENT);
            }
            for (var invalidId : List.of("", "invalid", "1-1-1-1-1")) {
                answer.set(decision().setAssessmentId(invalidId).build());
                assertUnavailable(risk, null);
            }
        });
    }

    @Test void dispatchRpcFailuresNeverAllowPaymentOrImplyAConfirmedRejection() throws Exception {
        withService(risk -> {
            for (var status : List.of(Status.NOT_FOUND, Status.ALREADY_EXISTS, Status.PERMISSION_DENIED, Status.UNAUTHENTICATED,
                    Status.INVALID_ARGUMENT, Status.UNIMPLEMENTED, Status.UNAVAILABLE, Status.DEADLINE_EXCEEDED)) {
                answer.set(status);
                assertUnavailable(risk, ASSESSMENT);
            }
            assertThat(dispatch.get()).isNotNull();
        });
    }

    @Test void missingConfigurationBlocksAndPartialConfigurationFails() {
        var missing = new GrpcPaymentRisk(new AntiFraudProperties(null, null, null, null, 0));
        assertThatThrownBy(() -> missing.assess(submission(null))).hasMessage("SECURITY_REVIEW_UNAVAILABLE");
        assertUnavailable(missing, ASSESSMENT);
        assertThatThrownBy(() -> new AntiFraudProperties("localhost:1", null, null, null, 0)).isInstanceOf(IllegalArgumentException.class);
    }
    private static void assertUnavailable(GrpcPaymentRisk risk, UUID assessmentId) {
        assertThatThrownBy(() -> risk.permitsDispatch(payment(null), assessmentId))
                .isInstanceOfSatisfying(PaymentProblem.class, problem -> {
                    assertThat(problem.code()).isEqualTo("SECURITY_REVIEW_UNAVAILABLE");
                    assertThat(problem.httpStatus()).isEqualTo(503);
                });
    }
    private static Timestamp time(Instant instant) {
        return Timestamp.newBuilder().setSeconds(instant.getEpochSecond()).setNanos(instant.getNano()).build();
    }
    private static PaymentDispatchDecision.Builder decision() {
        return PaymentDispatchDecision.newBuilder().setAssessmentId(ASSESSMENT.toString()).setClientId(CLIENT.toString())
                .setPaymentId(PAYMENT.toString()).setContentHash("a".repeat(64)).setAllowed(true).setCheckedAt(time(Instant.now()));
    }
    private static PaymentSnapshot payment(UUID ownAccount) {
        var submission = submission(ownAccount);
        return new PaymentSnapshot(PAYMENT, CLIENT, CLIENT, submission.data(), PaymentState.SENDING, 6, submission.contentHash(),
                null, null, null, submission.requestedAt(), submission.requestedAt());
    }
    private static PaymentRiskAssessment.Builder value(PaymentRiskStatus status) {
        return PaymentRiskAssessment.newBuilder().setAssessmentId(ASSESSMENT.toString()).setPaymentId(PAYMENT.toString()).setPaymentRevision(3).setStatus(status);
    }
    private static PaymentRisk.Submission submission(UUID ownAccount) { return submission(ownAccount, "UAH"); }
    private static PaymentRisk.Submission submission(UUID ownAccount, String currency) {
        var date = LocalDate.of(2026, 12, 26);
        return new PaymentRisk.Submission(CLIENT, CLIENT, PAYMENT, 3, "a".repeat(64), Instant.now(), new PaymentData(PaymentType.DOMESTIC, CLIENT, ownAccount, "1", date, date,
                100L, currency, "Services", new Party("UA713223130000026000999010090", "Beneficiary", "12345678", "322313", "Bank", "UA", null), List.of(), null, null, null, null));
    }
}
