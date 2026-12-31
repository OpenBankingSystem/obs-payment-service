package ua.obs.payment.integration.compliance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.grpc.Status;
import io.grpc.netty.GrpcSslContexts;
import io.grpc.netty.NettyServerBuilder;
import io.grpc.stub.StreamObserver;
import io.netty.handler.ssl.ClientAuth;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import ua.obs.payment.domain.*;
import ua.obs.payment.integration.compliancewire.ScreenRequest;
import ua.obs.payment.integration.compliancewire.ScreenResponse;
import ua.obs.payment.integration.compliancewire.ScreeningServiceGrpc;
import ua.obs.payment.integration.compliancewire.ScreeningStatus;
import ua.obs.payment.testsupport.TlsTestMaterial;

class GrpcPaymentScreeningTest {
    private static final UUID CLIENT = UUID.randomUUID(), PAYMENT = UUID.randomUUID();
    private static final LocalDate DATE = LocalDate.of(2026, 12, 26);

    @Test void missingConfigurationBlocksProtectedPaymentsButKeepsOwnAccountTransfersAvailable() {
        for (var properties : List.of(new ComplianceProperties(null, null, null, null, 0),
                new ComplianceProperties("", " ", "", "", 3000))) {
            var screening = new ComplianceConfiguration().paymentScreening(properties);
            unavailable(screening, swift());
            for (var type : List.of(PaymentType.DOMESTIC, PaymentType.DOMESTIC_FX, PaymentType.INSTANT))
                unavailable(screening, transfer(type, null, swift().beneficiary()));
            unavailable(screening, transfer(PaymentType.INTERNAL, PAYMENT, swift().beneficiary()));
            screening.requireClear(CLIENT, PAYMENT, transfer(PaymentType.INTERNAL, PAYMENT, null));
        }
    }

    @Test void partialConfigurationDoesNotStartAnInsecureClient() {
        assertThatThrownBy(() -> new ComplianceProperties("localhost:1", "", "", "", 3000))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ComplianceProperties(" ", "certificate", "key", "ca", 3000))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test void sendsEveryPartyAndLetsOnlyAClearPaymentThrough() throws Exception {
        var answer = new AtomicReference<Object>();
        var screeningId = new AtomicReference<>(UUID.randomUUID().toString());
        var received = new AtomicReference<ScreenRequest>();
        try (var tls = new TlsTestMaterial()) {
            var server = tls.leaf("server");
            var client = tls.leaf("client");
            var compliance = NettyServerBuilder.forPort(0).sslContext(GrpcSslContexts.forServer(server.certificate().toFile(), server.key().toFile())
                    .trustManager(tls.authority.toFile()).clientAuth(ClientAuth.REQUIRE).build()).addService(new ScreeningServiceGrpc.ScreeningServiceImplBase() {
                @Override public void screen(ScreenRequest request, StreamObserver<ScreenResponse> observer) {
                    received.set(request);
                    if (answer.get() instanceof ScreeningStatus status) { observer.onNext(ScreenResponse.newBuilder().setStatus(status).setScreeningId(screeningId.get()).build()); observer.onCompleted(); }
                    else observer.onError(((Status) answer.get()).asRuntimeException());
                }
            }).build().start();
            try (var screening = new GrpcPaymentScreening(new ComplianceProperties("localhost:" + compliance.getPort(), client.certificate().toString(), client.key().toString(), tls.authority.toString(), 5000))) {
                answer.set(ScreeningStatus.SCREENING_STATUS_CLEAR);
                assertThatCode(() -> screening.requireClear(CLIENT, PAYMENT, swift())).doesNotThrowAnyException();
                assertThat(received.get().getSubjectId()).isEqualTo(PAYMENT.toString());
                assertThat(received.get().getPartiesList()).extracting(party -> party.getRole() + "|" + party.getName() + "|" + party.getCountry() + "|" + party.getIdentifiersList())
                        .containsExactly("beneficiary|Supplier|DE|[]", "beneficiary_bank|Bank|DE|[COBADEFFXXX]", "actual_payer|Real Payer|UA|[12345678]", "correspondent_1|Chase|US|[CHASUS33]");
                for (var invalid : List.of("", "not-a-screening", "1-2-3-4-5", new UUID(0, 0).toString())) {
                    screeningId.set(invalid);
                    unavailable(screening, swift());
                }
                screeningId.set(UUID.randomUUID().toString());
                for (var stop : List.of(ScreeningStatus.SCREENING_STATUS_REVIEW, ScreeningStatus.SCREENING_STATUS_BLOCKED)) {
                    answer.set(stop);
                    problem(screening, swift(), 409, "PAYMENT_UNDER_REVIEW");
                }
                for (var unknown : List.of(ScreeningStatus.SCREENING_STATUS_UNSPECIFIED, Status.FAILED_PRECONDITION, Status.UNAVAILABLE)) {
                    answer.set(unknown);
                    unavailable(screening, swift());
                }
                received.set(null);
                answer.set(ScreeningStatus.SCREENING_STATUS_CLEAR);
                unavailable(screening, transfer(PaymentType.DOMESTIC, null, null));
                unavailable(screening, transfer(PaymentType.INTERNAL, null, null));
                unavailable(screening, transfer(PaymentType.INTERNAL, CLIENT, null));
                screening.requireClear(CLIENT, PAYMENT, transfer(PaymentType.INTERNAL, PAYMENT, null));
                assertThat(received.get()).as("own accounts have no other party").isNull();
                screening.requireClear(CLIENT, PAYMENT, transfer(PaymentType.INTERNAL, PAYMENT, swift().beneficiary()));
                assertThat(received.get().getParties(0).getRole()).isEqualTo("beneficiary");
            } finally { compliance.shutdownNow(); }
        }
    }
    private static PaymentData transfer(PaymentType type, UUID destination, Party beneficiary) {
        return new PaymentData(type, CLIENT, destination, "1", DATE, DATE, 100L, "UAH", "Transfer",
                beneficiary, List.of(), null, null, null);
    }
    private static void unavailable(PaymentScreening screening, PaymentData payment) {
        problem(screening, payment, 503, "COMPLIANCE_UNAVAILABLE");
    }
    private static void problem(PaymentScreening screening, PaymentData data, int status, String code) {
        assertThatThrownBy(() -> screening.requireClear(CLIENT, PAYMENT, data)).isInstanceOfSatisfying(PaymentProblem.class, problem -> {
            assertThat(problem.httpStatus()).isEqualTo(status);
            assertThat(problem.code()).isEqualTo(code);
        });
    }
    private static PaymentData swift() {
        return new PaymentData(PaymentType.SWIFT, CLIENT, null, "SW-1", DATE, DATE, 100L, "EUR", "Invoice", new Party("DE89370400440532013000", "Supplier", null, null, "Bank", "DE", "Berlin"), List.of(),
                new Party(null, "Real Payer", "12345678", null, null, "UA", null), null, new SwiftDetails("COBADEFFXXX", "Frankfurt", "SHAR", CLIENT, "2507",
                List.of(new Correspondent("CHASUS33", "Chase", null, "US", null, null, null))), null);
    }
}
