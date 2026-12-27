package ua.obs.payment;

import io.grpc.ManagedChannel;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.grpc.netty.GrpcSslContexts;
import io.grpc.netty.NettyChannelBuilder;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.time.LocalDate;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.ObjectMapper;
import ua.obs.payment.api.v1.*;
import ua.obs.payment.application.PaymentDispatchStore;
import ua.obs.payment.application.PaymentOperations;
import ua.obs.payment.application.PaymentReads;
import ua.obs.payment.domain.PaymentActor;
import ua.obs.payment.domain.PaymentProblem;
import ua.obs.payment.domain.PaymentSnapshot;
import ua.obs.payment.integration.*;
import ua.obs.payment.testsupport.TlsTestMaterial;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Real lifecycle, database, REST and mTLS with controlled access, risk, sanctions and bank dependencies. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.grpc.server.port=0", "payment.dispatch.enabled=false", "management.tracing.enabled=false",
        "management.otlp.metrics.export.enabled=false", "obs.audit.relay-enabled=false"})
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class SwiftTrackingIntegrationTest {
    private static final UUID USER = UUID.randomUUID(), CLIENT = UUID.randomUUID(), SOURCE = UUID.randomUUID(), FEE = UUID.randomUUID();
    private static final String DELEGATED = "spiffe://obs.test/payment-consumer", BANK = "spiffe://obs.test/bank";
    private static final LocalDate DATE = LocalDate.of(2026, 10, 12);
    private static final Instant SENT_AT = Instant.parse("2026-10-12T09:00:00Z");
    private static final PostgreSQLContainer DATABASE = new PostgreSQLContainer("postgres:18-alpine");
    private static final List<ManagedChannel> CHANNELS = new ArrayList<>();
    private static TlsTestMaterial pki;
    private static TlsTestMaterial.Leaf server, reader, bank;
    static {
        try {
            DATABASE.start();
            pki = new TlsTestMaterial();
            server = pki.leaf("server"); reader = pki.leaf("reader", DELEGATED); bank = pki.leaf("bank", BANK);
        } catch (Exception failure) { throw new ExceptionInInitializerError(failure); }
    }

    @DynamicPropertySource static void properties(DynamicPropertyRegistry values) {
        values.add("spring.datasource.url", DATABASE::getJdbcUrl);
        values.add("spring.datasource.username", DATABASE::getUsername);
        values.add("spring.datasource.password", DATABASE::getPassword);
        values.add("spring.ssl.bundle.pem.payment-server.keystore.certificate", () -> server.certificate().toString());
        values.add("spring.ssl.bundle.pem.payment-server.keystore.private-key", () -> server.key().toString());
        values.add("spring.ssl.bundle.pem.payment-server.truststore.certificate", () -> pki.authority.toString());
        values.add("payment.workloads.delegated-callers", () -> DELEGATED);
        values.add("payment.workloads.bank-updaters", () -> BANK);
    }

    @Value("${local.server.port}") int httpPort;
    @Autowired org.springframework.grpc.server.lifecycle.GrpcServerLifecycle grpc;
    @Autowired PaymentOperations payments;
    @Autowired PaymentReads reads;
    @Autowired PaymentDispatchStore dispatch;
    @Autowired JdbcTemplate sql;
    @Autowired ObjectMapper json;
    @MockitoBean PaymentAccess access;
    @MockitoBean BankGateway gateway;
    @MockitoBean ua.obs.payment.integration.compliance.PaymentScreening screening;
    @MockitoBean ua.obs.payment.integration.antifraud.PaymentRisk risk;
    private final PaymentActor actor = new PaymentActor(USER, USER, CLIENT, "valid", "rest");

    @BeforeEach void prepare() {
        reset(access);
        when(access.authenticate(eq("valid"), anyString())).thenReturn(actor);
        when(access.checkAccounts(any(), any())).thenReturn(new AccountCheck(true, "ALLOWED", 1, 1));
        when(risk.assess(any())).thenReturn(new ua.obs.payment.integration.antifraud.PaymentRisk.Assessment(
                UUID.randomUUID(), ua.obs.payment.integration.antifraud.PaymentRisk.Status.CLEARED));
    }
    @AfterAll static void close() throws Exception {
        for (var channel : CHANNELS) channel.shutdownNow().awaitTermination(5, TimeUnit.SECONDS);
        DATABASE.stop(); pki.close();
    }

    @Test void uetrIsAssignedOnFirstSubmissionAndSurvivesRetriesUnlessTheBankReplacesIt() {
        var payment = authorized(swift());
        assertThat(reads.get(actor, payment.id()).uetr()).isNull();
        payments.submit(actor, key(), payment.id(), payment.revision());
        var first = dispatch.claim().orElseThrow();
        assertThat(first.payment().uetr().version()).isEqualTo(4);
        dispatch.complete(first, BankResult.retry("BANK_CONNECTOR_UNAVAILABLE"));
        sql.update("update payment.dispatch_outbox set available_at = now() - interval '1 minute' where payment_id = ?", payment.id());
        var second = dispatch.claim().orElseThrow();
        assertThat(second.payment().uetr()).isEqualTo(first.payment().uetr());
        assertThat(second.payment().contentHash()).isEqualTo(payment.contentHash());
        var replacement = UUID.randomUUID();
        dispatch.complete(second, new BankResult(true, "BANK-" + payment.id(), "BANK_ACCEPTED", false, replacement));
        assertThat(reads.get(actor, payment.id()).uetr()).isEqualTo(replacement);
    }

    @Test void stepsAreIdempotentOrderedByBankTimeAndNeverChangeThePayment() throws Exception {
        var sent = inBank();
        var updater = stub(bank);
        var onTheWay = step(sent, "step-1", SwiftTrackingStatus.SWIFT_TRACKING_STATUS_ACSP, 60).setReasonCode("G000")
                .setNextAgentBic("CHASUS33").setAmountMinor(100000).setCurrency("EUR").setFeeMinor(1500).setFeeCurrency("EUR").build();
        var stored = updater.recordSwiftTracking(onTheWay);
        assertThat(updater.recordSwiftTracking(onTheWay)).isEqualTo(stored);
        assertStatus(() -> updater.recordSwiftTracking(onTheWay.toBuilder().setReasonCode("G001").build()), Status.Code.ABORTED);
        updater.recordSwiftTracking(step(sent, "step-3", SwiftTrackingStatus.SWIFT_TRACKING_STATUS_ACCC, 180).build());
        // Delivered late: it is older than the credit confirmation and must not replace it.
        updater.recordSwiftTracking(step(sent, "step-2", SwiftTrackingStatus.SWIFT_TRACKING_STATUS_PDNG, 120).setReasonCode("G003").build());

        var response = get(sent.id(), "valid");
        assertThat(response.statusCode()).isEqualTo(200);
        var body = json.readTree(response.body());
        assertThat(body.get("uetr").asText()).isEqualTo(sent.uetr().toString());
        assertThat(body.get("status").asText()).isEqualTo("ACCC");
        assertThat(body.get("events").size()).isEqualTo(3);
        assertThat(body.get("events").get(2).get("feeMinor").asLong()).isEqualTo(1500);
        assertThat(body.get("events").get(2).get("nextAgentBic").asText()).isEqualTo("CHASUS33");
        var delegated = stub(reader).getSwiftTracking(GetSwiftTrackingRequest.newBuilder().setCorporateContextToken("valid")
                .setPaymentId(sent.id().toString()).build());
        assertThat(delegated.getStatus()).isEqualTo(SwiftTrackingStatus.SWIFT_TRACKING_STATUS_ACCC);
        assertThat(delegated.getEvents(2)).isEqualTo(stored);
        assertThat(reads.get(actor, sent.id())).isEqualTo(sent);
        assertThat(sql.queryForObject("select count(*) from payment.audit_outbox where payload::jsonb->>'action' = 'PAYMENT_SWIFT_TRACKED' "
                + "and payload::jsonb->>'outcome' = 'AUDIT_OUTCOME_SUCCESS'", Long.class)).isGreaterThanOrEqualTo(3);
    }

    @Test void invalidForeignAndUnauthorizedStepsAreRefused() {
        var sent = inBank();
        var updater = stub(bank);
        var valid = step(sent, "refused", SwiftTrackingStatus.SWIFT_TRACKING_STATUS_ACSP, 60).build();
        for (var invalid : List.of(valid.toBuilder().clearStatus().build(), valid.toBuilder().setAgentBic("BANK").build(),
                valid.toBuilder().setNextAgentBic("BANK").build(), valid.toBuilder().setReasonCode("free text").build(),
                valid.toBuilder().setAmountMinor(1).build(), valid.toBuilder().setFeeMinor(0).setFeeCurrency("EUR").build(),
                valid.toBuilder().setFeeMinor(1).setFeeCurrency("ZZZ").build(), valid.toBuilder().clearReportedAt().build(),
                valid.toBuilder().setReportedAt(timestamp(Instant.now().plusSeconds(600))).build(), valid.toBuilder().setEventId("").build()))
            assertStatus(() -> updater.recordSwiftTracking(invalid), Status.Code.INVALID_ARGUMENT);
        assertStatus(() -> updater.recordSwiftTracking(valid.toBuilder().setUetr(UUID.randomUUID().toString()).build()), Status.Code.ABORTED);
        assertStatus(() -> updater.recordSwiftTracking(valid.toBuilder().setClientId(UUID.randomUUID().toString()).build()), Status.Code.NOT_FOUND);
        assertStatus(() -> stub(reader).recordSwiftTracking(valid), Status.Code.PERMISSION_DENIED);
        assertStatus(() -> updater.getSwiftTracking(GetSwiftTrackingRequest.newBuilder().setCorporateContextToken("valid")
                .setPaymentId(sent.id().toString()).build()), Status.Code.PERMISSION_DENIED);
    }

    @Test void readsRequirePaymentAccessAndASwiftPayment() throws Exception {
        var draft = payments.create(actor, key(), swift());
        var body = json.readTree(get(draft.id(), "valid").body());
        assertThat(body.get("uetr").isNull()).isTrue();
        assertThat(body.get("events").isEmpty()).isTrue();
        var domestic = payments.create(actor, key(), new ua.obs.payment.domain.PaymentData(ua.obs.payment.domain.PaymentType.DOMESTIC,
                SOURCE, null, null, null, null, null, null, null, null, List.of(), null, null, null));
        assertThat(get(domestic.id(), "valid").statusCode()).isEqualTo(404);
        assertThat(get(UUID.randomUUID(), "valid").statusCode()).isEqualTo(404);
        assertThat(get(draft.id(), null).statusCode()).isEqualTo(401);
        doThrow(new PaymentProblem(403, "PERMISSION_DENIED")).when(access).require(actor, "PAYMENTS_READ", "READ", draft.id().toString());
        assertThat(get(draft.id(), "valid").statusCode()).isEqualTo(403);
    }

    private PaymentSnapshot inBank() {
        var payment = authorized(swift());
        payments.submit(actor, key(), payment.id(), payment.revision());
        dispatch.complete(dispatch.claim().orElseThrow(), new BankResult(true, "BANK-" + payment.id(), "BANK_ACCEPTED", false));
        return reads.get(actor, payment.id());
    }
    private PaymentSnapshot authorized(ua.obs.payment.domain.PaymentData data) {
        var created = payments.create(actor, key(), data);
        var ready = payments.ready(actor, key(), created.id(), created.revision());
        return payments.authorize(CLIENT, ready.id(), ready.revision(), ready.contentHash(), "signature-bundle", key(), "spiffe://obs.test/signer");
    }
    private static ua.obs.payment.domain.PaymentData swift() {
        return new ua.obs.payment.domain.PaymentData(ua.obs.payment.domain.PaymentType.SWIFT, SOURCE, null, "SW-1", DATE, DATE, 100000L, "EUR",
                "Invoice 1", new ua.obs.payment.domain.Party("DE89370400440532013000", "Supplier GmbH", null, null, "Commerzbank", "DE", "Berlin"),
                List.of(), null, null, new ua.obs.payment.domain.SwiftDetails("COBADEFFXXX", "Frankfurt", "SHAR", FEE, "SERV", List.of()));
    }
    private static RecordSwiftTrackingRequest.Builder step(PaymentSnapshot payment, String event, SwiftTrackingStatus status, long minutes) {
        return RecordSwiftTrackingRequest.newBuilder().setClientId(CLIENT.toString()).setPaymentId(payment.id().toString())
                .setUetr(payment.uetr().toString()).setEventId(event + "." + payment.id()).setStatus(status).setAgentBic("COBADEFFXXX")
                .setReportedAt(timestamp(SENT_AT.plusSeconds(minutes * 60)));
    }
    private static String key() { return UUID.randomUUID().toString(); }
    private HttpResponse<String> get(UUID payment, String token) throws Exception {
        var builder = HttpRequest.newBuilder(URI.create("http://localhost:" + httpPort + "/api/v1/payments/" + payment + "/swift-tracking"));
        if (token != null) builder.header("Authorization", "Bearer " + token);
        try (var http = HttpClient.newHttpClient()) { return http.send(builder.GET().build(), HttpResponse.BodyHandlers.ofString()); }
    }
    private PaymentSwiftTrackingServiceGrpc.PaymentSwiftTrackingServiceBlockingStub stub(TlsTestMaterial.Leaf certificate) {
        try {
            var tls = GrpcSslContexts.forClient().trustManager(pki.authority.toFile())
                    .keyManager(certificate.certificate().toFile(), certificate.key().toFile()).build();
            var channel = NettyChannelBuilder.forAddress("localhost", grpc.getPort()).sslContext(tls).build();
            CHANNELS.add(channel);
            return PaymentSwiftTrackingServiceGrpc.newBlockingStub(channel).withDeadlineAfter(10, TimeUnit.SECONDS);
        } catch (java.io.IOException failure) { throw new AssertionError(failure); }
    }
    private static com.google.protobuf.Timestamp timestamp(Instant value) {
        return com.google.protobuf.Timestamp.newBuilder().setSeconds(value.getEpochSecond()).setNanos(value.getNano()).build();
    }
    private static void assertStatus(ThrowingCallable action, Status.Code expected) {
        assertThatThrownBy(action).isInstanceOfSatisfying(StatusRuntimeException.class,
                failure -> assertThat(failure.getStatus().getCode()).isEqualTo(expected));
    }
}
