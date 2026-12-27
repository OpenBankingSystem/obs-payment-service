package ua.obs.payment;

import io.grpc.ManagedChannel;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.grpc.netty.GrpcSslContexts;
import io.grpc.netty.NettyChannelBuilder;
import java.math.BigInteger;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.*;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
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
import ua.obs.payment.domain.PaymentActor;
import ua.obs.payment.domain.PaymentProblem;
import ua.obs.payment.integration.BankGateway;
import ua.obs.payment.integration.PaymentAccess;
import ua.obs.payment.integration.PaymentAccount;
import ua.obs.payment.testsupport.TlsTestMaterial;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Real ledger persistence, sums, REST and allowlisted mTLS ingress; account authorization is controlled. */
@org.springframework.test.context.TestPropertySource(properties="obs.audit.relay-enabled=false")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.grpc.server.port=0", "payment.dispatch.enabled=false", "management.tracing.enabled=false",
        "management.otlp.metrics.export.enabled=false"})
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class AccountOperationsIntegrationTest {
    private static final UUID USER = UUID.randomUUID();
    private static final UUID CLIENT = UUID.randomUUID();
    private static final UUID ACCOUNT = UUID.randomUUID();
    private static final UUID OTHER_ACCOUNT = UUID.randomUUID();
    private static final UUID OTHER_CLIENT = UUID.randomUUID();
    private static final String DELEGATED = "spiffe://obs.test/payment-consumer";
    private static final String BANK = "spiffe://obs.test/bank";
    private static final PostgreSQLContainer DATABASE = new PostgreSQLContainer("postgres:18-alpine");
    private static final List<ManagedChannel> CHANNELS = new ArrayList<>();
    private static TlsTestMaterial pki;
    private static TlsTestMaterial.Leaf serverCertificate, userCertificate, bankCertificate, unknownCertificate;
    static {
        try {
            DATABASE.start();
            pki = new TlsTestMaterial();
            serverCertificate = pki.leaf("server");
            userCertificate = pki.leaf("reader", DELEGATED);
            bankCertificate = pki.leaf("bank", BANK);
            unknownCertificate = pki.leaf("unknown", "spiffe://obs.test/unknown");
        } catch (Exception failure) { throw new ExceptionInInitializerError(failure); }
    }

    @DynamicPropertySource static void properties(DynamicPropertyRegistry values) {
        values.add("spring.datasource.url", DATABASE::getJdbcUrl);
        values.add("spring.datasource.username", DATABASE::getUsername);
        values.add("spring.datasource.password", DATABASE::getPassword);
        values.add("spring.ssl.bundle.pem.payment-server.keystore.certificate", () -> serverCertificate.certificate().toString());
        values.add("spring.ssl.bundle.pem.payment-server.keystore.private-key", () -> serverCertificate.key().toString());
        values.add("spring.ssl.bundle.pem.payment-server.truststore.certificate", () -> pki.authority.toString());
        values.add("payment.workloads.delegated-callers", () -> DELEGATED);
        values.add("payment.workloads.bank-updaters", () -> BANK);
    }

    @Value("${local.server.port}") int httpPort;
    @Autowired org.springframework.grpc.server.lifecycle.GrpcServerLifecycle grpc;
    @Autowired JdbcTemplate sql;
    @Autowired ObjectMapper json;
    @MockitoBean PaymentAccess access;
    @MockitoBean BankGateway gateway;
    private final HttpClient http = HttpClient.newHttpClient();
    private final PaymentActor actor = new PaymentActor(USER, USER, CLIENT, "valid", "rest");

    @BeforeEach void prepare() {
        sql.execute("TRUNCATE payment.account_operations, payment.payments CASCADE");
        reset(access);
        when(access.authenticate(eq("valid"), anyString())).thenReturn(actor);
        when(access.readAccount(eq(actor), any(UUID.class))).thenAnswer(invocation ->
                new PaymentAccount(invocation.getArgument(1), "UA713223130000026000999010090", "Main account", "UAH", 98765L));
        doAnswer(invocation -> {
            if (!CLIENT.equals(invocation.getArgument(0))) throw new PaymentProblem(403, "OPERATION_ACCOUNT_DENIED");
            if (!"UAH".equals(invocation.getArgument(2))) throw new PaymentProblem(403, "OPERATION_ACCOUNT_DENIED");
            return null;
        }).when(access).requireOperationAccount(any(), any(), any());
    }

    @AfterAll static void close() throws Exception {
        for (var channel : CHANNELS) channel.shutdownNow().awaitTermination(5, TimeUnit.SECONDS);
        DATABASE.stop(); pki.close();
    }

    @Test void bankReplaysAreDurableConcurrentScopedAndDoNotCreateInstructions() throws Exception {
        var bank = stub(bankCertificate);
        var command = command("bank-1", ACCOUNT, AccountOperationDirection.ACCOUNT_OPERATION_DIRECTION_INCOMING,
                12345L, Instant.parse("2026-10-11T09:00:00.123456789Z"));
        var first = bank.recordAccountOperation(command);
        assertThat(first.getOccurredAt().getNanos()).isEqualTo(123456000);
        assertThat(bank.recordAccountOperation(command)).isEqualTo(first);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var one = executor.submit(() -> bank.recordAccountOperation(command));
            var two = executor.submit(() -> bank.recordAccountOperation(command));
            assertThat(one.get(10, TimeUnit.SECONDS)).isEqualTo(first);
            assertThat(two.get(10, TimeUnit.SECONDS)).isEqualTo(first);
        }
        assertStatus(() -> bank.recordAccountOperation(command.toBuilder().setAmountMinor(12346L).build()), Status.Code.ABORTED);
        assertStatus(() -> bank.recordAccountOperation(command.toBuilder().setOccurredAt(timestamp(
                Instant.parse("2026-10-11T09:00:00.123456788Z"))).build()), Status.Code.ABORTED);
        var another = bank.recordAccountOperation(command.toBuilder().setAccountId(OTHER_ACCOUNT.toString()).build());
        assertThat(another.getId()).isNotEqualTo(first.getId());
        assertStatus(() -> bank.recordAccountOperation(command.toBuilder().setClientId(OTHER_CLIENT.toString()).build()),
                Status.Code.PERMISSION_DENIED);
        assertThat(sql.queryForObject("select count(*) from payment.account_operations", Long.class)).isEqualTo(2);
        assertThat(sql.queryForObject("select count(*) from payment.payments", Long.class)).isZero();
        verify(access, times(3)).requireOperationAccount(any(), any(), any());
    }

    @Test void datedReadsAreNewestFirstAndSummariesCoverEveryPageWithoutOverflow() throws Exception {
        var bank = stub(bankCertificate);
        // Kyiv's 2026-10-25 calendar day is 25 hours due to the DST transition.
        var from = Instant.parse("2026-10-24T21:00:00Z");
        var until = Instant.parse("2026-10-25T22:00:00Z");
        bank.recordAccountOperation(command("before", ACCOUNT, AccountOperationDirection.ACCOUNT_OPERATION_DIRECTION_INCOMING, 1, from.minusSeconds(1)));
        var first = bank.recordAccountOperation(command("start", ACCOUNT, AccountOperationDirection.ACCOUNT_OPERATION_DIRECTION_INCOMING,
                Long.MAX_VALUE, from));
        var second = bank.recordAccountOperation(command("middle", ACCOUNT, AccountOperationDirection.ACCOUNT_OPERATION_DIRECTION_INCOMING,
                Long.MAX_VALUE, from.plusSeconds(60)));
        var third = bank.recordAccountOperation(command("end", ACCOUNT, AccountOperationDirection.ACCOUNT_OPERATION_DIRECTION_OUTGOING,
                123, until.minusSeconds(1)));
        bank.recordAccountOperation(command("after", ACCOUNT, AccountOperationDirection.ACCOUNT_OPERATION_DIRECTION_OUTGOING, 1, until));
        bank.recordAccountOperation(command("other-account", OTHER_ACCOUNT, AccountOperationDirection.ACCOUNT_OPERATION_DIRECTION_INCOMING, 999, from));
        var reader = stub(userCertificate);
        var query = ListAccountOperationsRequest.newBuilder().setCorporateContextToken("valid").setAccountId(ACCOUNT.toString())
                .setFrom("2026-10-25").setTo("2026-10-25").setSize(2);
        var page = reader.listAccountOperations(query.build());
        assertThat(page.getCurrency()).isEqualTo("UAH");
        assertThat(page.getOperationsList()).extracting(AccountOperation::getId).containsExactly(third.getId(), second.getId());
        assertThat(page.getHasNext()).isTrue();
        var next = reader.listAccountOperations(query.setPage(1).build());
        assertThat(next.getOperationsList()).extracting(AccountOperation::getId).containsExactly(first.getId());
        assertThat(next.getHasNext()).isFalse();
        var summaryQuery = SummarizeAccountOperationsRequest.newBuilder().setCorporateContextToken("valid")
                .setAccountId(ACCOUNT.toString()).setFrom("2026-10-25").setTo("2026-10-25");
        var summary = reader.summarizeAccountOperations(summaryQuery.build());
        var incoming = BigInteger.valueOf(Long.MAX_VALUE).multiply(BigInteger.TWO);
        assertThat(summary.getTotalCount()).isEqualTo(3);
        assertThat(summary.getIncomingMinor()).isEqualTo(incoming.toString());
        assertThat(summary.getOutgoingMinor()).isEqualTo("123");
        assertThat(summary.getTotalMinor()).isEqualTo(incoming.add(BigInteger.valueOf(123)).toString());
        assertThat(summary.getNetMinor()).isEqualTo(incoming.subtract(BigInteger.valueOf(123)).toString());
        var outgoing = reader.summarizeAccountOperations(summaryQuery.setDirection(
                AccountOperationDirection.ACCOUNT_OPERATION_DIRECTION_OUTGOING).build());
        assertThat(outgoing.getIncomingCount()).isZero();
        assertThat(outgoing.getOutgoingCount()).isEqualTo(1);
        assertThat(outgoing.getNetMinor()).isEqualTo("-123");
        var rest = get("/operations/summary?from=2026-10-25&to=2026-10-25", "valid");
        assertThat(rest.statusCode()).isEqualTo(200);
        assertThat(json.readTree(rest.body()).get("incomingMinor").isTextual()).isTrue();
        assertThat(json.readTree(rest.body()).get("incomingMinor").asText()).isEqualTo(incoming.toString());
        var incomingPage = get("/operations?direction=INCOMING&from=2026-10-25&to=2026-10-25&size=1", "valid");
        assertThat(incomingPage.statusCode()).isEqualTo(200);
        assertThat(json.readTree(incomingPage.body()).get("operations").size()).isEqualTo(1);
        verify(access, atLeastOnce()).require(actor, "PAYMENTS_READ", "READ", ACCOUNT.toString());
        verify(access, atLeastOnce()).readAccount(actor, ACCOUNT);
    }

    @Test void emptyTotalsAndValidationDoNotBypassPermissionsOrAccountAccess() throws Exception {
        var reader = stub(userCertificate);
        var summary = reader.summarizeAccountOperations(SummarizeAccountOperationsRequest.newBuilder()
                .setCorporateContextToken("valid").setAccountId(ACCOUNT.toString()).build());
        assertThat(summary.getTotalCount()).isZero();
        assertThat(summary.getTotalMinor()).isEqualTo("0");
        var list = ListAccountOperationsRequest.newBuilder().setCorporateContextToken("valid").setAccountId(ACCOUNT.toString());
        for (var invalid : List.of(list.clone().setSize(0).build(), list.clone().setPage(-1).build(),
                list.clone().setDirection(AccountOperationDirection.ACCOUNT_OPERATION_DIRECTION_UNSPECIFIED).build(),
                list.clone().setFrom("2026-10-26").setTo("2026-10-25").build(), list.clone().setFrom("25.10.2026").build()))
            assertStatus(() -> reader.listAccountOperations(invalid), Status.Code.INVALID_ARGUMENT);
        for (var invalid : List.of("/operations?size=0", "/operations?direction=UNKNOWN", "/operations?from=bad",
                "/operations/summary?from=2026-10-26&to=2026-10-25"))
            assertThat(get(invalid, "valid").statusCode()).isEqualTo(400);
        assertThat(get("/operations", null).statusCode()).isEqualTo(401);
        doThrow(new PaymentProblem(403, "PERMISSION_DENIED")).when(access).require(actor, "PAYMENTS_READ", "READ", ACCOUNT.toString());
        assertThat(get("/operations", "valid").statusCode()).isEqualTo(403);
        assertStatus(() -> reader.listAccountOperations(list.build()), Status.Code.PERMISSION_DENIED);
        doNothing().when(access).require(actor, "PAYMENTS_READ", "READ", ACCOUNT.toString());
        when(access.readAccount(actor, ACCOUNT)).thenThrow(new PaymentProblem(404, "ACCOUNT_NOT_FOUND"));
        assertThat(get("/operations", "valid").statusCode()).isEqualTo(404);
        assertStatus(() -> reader.listAccountOperations(list.build()), Status.Code.NOT_FOUND);
    }

    @Test void bankIngressRejectsInvalidPayloadsAndEveryOtherWorkloadRole() throws Exception {
        var bank = stub(bankCertificate);
        var valid = command("invalid", ACCOUNT, AccountOperationDirection.ACCOUNT_OPERATION_DIRECTION_INCOMING,
                123, Instant.parse("2026-10-11T12:00:00Z"));
        for (var invalid : List.of(valid.toBuilder().setDirection(AccountOperationDirection.ACCOUNT_OPERATION_DIRECTION_ALL).build(),
                valid.toBuilder().clearDirection().build(), valid.toBuilder().setAmountMinor(0).build(),
                valid.toBuilder().setCurrency("980").build(), valid.toBuilder().setCurrency("ZZZ").build(),
                valid.toBuilder().clearOccurredAt().build(), valid.toBuilder().setOccurredAt(com.google.protobuf.Timestamp.newBuilder().setNanos(-1)).build(),
                valid.toBuilder().clearBankOperationId().build(), valid.toBuilder().setPurpose("\u0000").build(),
                valid.toBuilder().setBankOperationId("bank 1").build(), valid.toBuilder().setCounterpartyIban("ua71 3223").build(),
                valid.toBuilder().setOccurredAt(timestamp(Instant.now().plusSeconds(600))).build(),
                valid.toBuilder().setOccurredAt(timestamp(Instant.parse("1999-12-31T23:59:59Z"))).build(),
                valid.toBuilder().setBookingDate("11.10.2026").build(), valid.toBuilder().setBookingDate("1999-12-31").build(),
                valid.toBuilder().setValueDate("2026-02-30").build(), valid.toBuilder().setCounterpartyTaxId("1234-5678").build(),
                valid.toBuilder().setDocumentNumber("x".repeat(65)).build()))
            assertStatus(() -> bank.recordAccountOperation(invalid), Status.Code.INVALID_ARGUMENT);
        assertStatus(() -> bank.recordAccountOperation(valid.toBuilder().setPaymentId(UUID.randomUUID().toString()).build()), Status.Code.NOT_FOUND);
        assertStatus(() -> stub(userCertificate).recordAccountOperation(valid), Status.Code.PERMISSION_DENIED);
        assertStatus(() -> stub(unknownCertificate).recordAccountOperation(valid), Status.Code.PERMISSION_DENIED);
        assertStatus(() -> bank.listAccountOperations(ListAccountOperationsRequest.newBuilder()
                .setCorporateContextToken("valid").setAccountId(ACCOUNT.toString()).build()), Status.Code.PERMISSION_DENIED);
        assertThat(sql.queryForObject("select count(*) from payment.account_operations", Long.class)).isZero();
        assertThat(sql.queryForObject("select count(*) from payment.account_operation_outbox", Long.class)).isZero();
    }

    @Test void statementDetailsAreStoredReturnedAndPartOfTheIdempotencyIdentity() throws Exception {
        var bank = stub(bankCertificate);
        var detailed = command("detailed", ACCOUNT, AccountOperationDirection.ACCOUNT_OPERATION_DIRECTION_INCOMING, 100,
                Instant.parse("2026-10-11T22:30:00Z")).toBuilder().setBookingDate("2026-10-12").setValueDate("2026-10-11")
                .setCounterpartyTaxId("12345678").setDocumentNumber("D-1").build();
        var stored = bank.recordAccountOperation(detailed);
        assertThat(stored.getBookingDate()).isEqualTo("2026-10-12");
        assertThat(stored.getValueDate()).isEqualTo("2026-10-11");
        assertThat(stored.getCounterpartyTaxId()).isEqualTo("12345678");
        assertThat(stored.getDocumentNumber()).isEqualTo("D-1");
        assertThat(bank.recordAccountOperation(detailed)).isEqualTo(stored);
        assertStatus(() -> bank.recordAccountOperation(detailed.toBuilder().setDocumentNumber("D-2").build()), Status.Code.ABORTED);
        var page = json.readTree(get("/operations", "valid").body()).get("operations").get(0);
        assertThat(page.get("bookingDate").asText()).isEqualTo("2026-10-12");
        assertThat(page.get("documentNumber").asText()).isEqualTo("D-1");
    }

    private HttpResponse<String> get(String suffix, String token) throws Exception {
        var builder = HttpRequest.newBuilder(URI.create("http://localhost:" + httpPort + "/api/v1/payments/accounts/" + ACCOUNT + suffix));
        if (token != null) builder.header("Authorization", "Bearer " + token);
        return http.send(builder.GET().build(), HttpResponse.BodyHandlers.ofString());
    }
    private PaymentAccountOperationsServiceGrpc.PaymentAccountOperationsServiceBlockingStub stub(TlsTestMaterial.Leaf certificate) throws Exception {
        var tls = GrpcSslContexts.forClient().trustManager(pki.authority.toFile())
                .keyManager(certificate.certificate().toFile(), certificate.key().toFile()).build();
        var channel = NettyChannelBuilder.forAddress("localhost", grpc.getPort()).sslContext(tls).build();
        CHANNELS.add(channel);
        return PaymentAccountOperationsServiceGrpc.newBlockingStub(channel).withDeadlineAfter(10, TimeUnit.SECONDS);
    }
    private static RecordAccountOperationRequest command(String bankId, UUID accountId, AccountOperationDirection direction,
            long amount, Instant at) {
        return RecordAccountOperationRequest.newBuilder().setClientId(CLIENT.toString()).setAccountId(accountId.toString())
                .setBankOperationId(bankId).setDirection(direction).setAmountMinor(amount).setCurrency("UAH")
                .setOccurredAt(timestamp(at)).setCounterpartyIban("UA713223130000026000999010090")
                .setCounterpartyName("Counterparty").setPurpose("Posted movement").build();
    }
    private static com.google.protobuf.Timestamp timestamp(Instant value) {
        return com.google.protobuf.Timestamp.newBuilder().setSeconds(value.getEpochSecond()).setNanos(value.getNano()).build();
    }
    private static void assertStatus(ThrowingCallable action, Status.Code expected) {
        assertThatThrownBy(action).isInstanceOfSatisfying(StatusRuntimeException.class,
                failure -> assertThat(failure.getStatus().getCode()).isEqualTo(expected));
    }
}
