package ua.obs.payment.integration.antifraud;

import static org.assertj.core.api.Assertions.*;

import io.grpc.Status;
import io.grpc.netty.*;
import io.grpc.stub.StreamObserver;
import io.netty.handler.ssl.ClientAuth;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import ua.obs.payment.domain.*;
import ua.obs.payment.integration.antifraudwire.*;
import ua.obs.payment.testsupport.TlsTestMaterial;

class GrpcPaymentRiskTest {
    private static final UUID CLIENT = UUID.randomUUID(), PAYMENT = UUID.randomUUID(), ASSESSMENT = UUID.randomUUID();

    @Test void describesThePaymentAndTreatsEveryUnknownAnswerAsNoDecision() throws Exception {
        var answer = new AtomicReference<Object>();
        var received = new AtomicReference<AssessPaymentRiskRequest>();
        try (var tls = new TlsTestMaterial()) {
            var server = tls.leaf("server"); var client = tls.leaf("client");
            var fraud = NettyServerBuilder.forPort(0).sslContext(GrpcSslContexts.forServer(server.certificate().toFile(), server.key().toFile())
                    .trustManager(tls.authority.toFile()).clientAuth(ClientAuth.REQUIRE).build()).addService(new PaymentRiskServiceGrpc.PaymentRiskServiceImplBase() {
                @Override public void assessPaymentRisk(AssessPaymentRiskRequest request, StreamObserver<PaymentRiskAssessment> observer) { received.set(request); reply(observer); }
                @Override public void getPaymentRiskAssessment(GetPaymentRiskAssessmentRequest request, StreamObserver<PaymentRiskAssessment> observer) { reply(observer); }
                private void reply(StreamObserver<PaymentRiskAssessment> observer) {
                    if (answer.get() instanceof PaymentRiskAssessment value) { observer.onNext(value); observer.onCompleted(); }
                    else observer.onError(((Status) answer.get()).asRuntimeException());
                }
            }).build().start();
            var risk = new GrpcPaymentRisk(new AntiFraudProperties("localhost:" + fraud.getPort(), client.certificate().toString(), client.key().toString(), tls.authority.toString(), 5000));
            try {
                answer.set(value(PaymentRiskStatus.PAYMENT_RISK_STATUS_PENDING_REVIEW).build());
                assertThat(risk.assess(submission(null))).isEqualTo(new PaymentRisk.Assessment(ASSESSMENT, PaymentRisk.Status.PENDING_REVIEW));
                assertThat(received.get().getIdempotencyKey()).isEqualTo("payment:" + PAYMENT + ":3");
                assertThat(received.get().getBeneficiaryAccount()).isEqualTo("UA713223130000026000999010090");
                assertThat(received.get().getBeneficiaryTaxId()).isEqualTo("12345678");
                risk.assess(submission(UUID.randomUUID()));
                assertThat(received.get().getBeneficiaryAccount()).as("own account").isEmpty();
                assertThat(risk.current(PAYMENT, ASSESSMENT).status().allowed()).isFalse();
                for (var unknown : List.of(value(PaymentRiskStatus.PAYMENT_RISK_STATUS_UNSPECIFIED).build(),
                        value(PaymentRiskStatus.PAYMENT_RISK_STATUS_CLEARED).setPaymentId(CLIENT.toString()).build(),
                        value(PaymentRiskStatus.PAYMENT_RISK_STATUS_CLEARED).setPaymentRevision(2).build(),
                        value(PaymentRiskStatus.PAYMENT_RISK_STATUS_CLEARED).setAssessmentId("x").build(),
                        Status.UNAVAILABLE, Status.PERMISSION_DENIED, Status.INVALID_ARGUMENT)) {
                    answer.set(unknown);
                    assertThatThrownBy(() -> risk.assess(submission(null))).hasMessage("SECURITY_REVIEW_UNAVAILABLE");
                }
                answer.set(Status.ALREADY_EXISTS);
                assertThatThrownBy(() -> risk.assess(submission(null))).hasMessage("PAYMENT_SUBMISSION_CONFLICT");
            } finally { risk.close(); fraud.shutdownNow(); }
        }
    }
    @Test void missingConfigurationBlocksAndPartialConfigurationFails() {
        assertThatThrownBy(() -> new GrpcPaymentRisk(new AntiFraudProperties(null, null, null, null, 0)).assess(submission(null))).hasMessage("SECURITY_REVIEW_UNAVAILABLE");
        assertThatThrownBy(() -> new AntiFraudProperties("localhost:1", null, null, null, 0)).isInstanceOf(IllegalArgumentException.class);
    }
    private static PaymentRiskAssessment.Builder value(PaymentRiskStatus status) {
        return PaymentRiskAssessment.newBuilder().setAssessmentId(ASSESSMENT.toString()).setPaymentId(PAYMENT.toString()).setPaymentRevision(3).setStatus(status);
    }
    private static PaymentRisk.Submission submission(UUID ownAccount) {
        var date = LocalDate.of(2026, 12, 26);
        return new PaymentRisk.Submission(CLIENT, CLIENT, PAYMENT, 3, "a".repeat(64), Instant.now(), new PaymentData(PaymentType.DOMESTIC, CLIENT, ownAccount, "1", date, date,
                100L, "UAH", "Services", new Party("UA713223130000026000999010090", "Beneficiary", "12345678", "322313", "Bank", "UA", null), List.of(), null, null, null, null));
    }
}
