package ua.obs.payment;

import io.grpc.*;
import io.grpc.netty.*;
import io.grpc.stub.StreamObserver;
import io.netty.handler.ssl.ClientAuth;
import java.net.URI;
import java.net.http.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.ObjectMapper;
import ua.obs.payment.application.*;
import ua.obs.payment.domain.*;
import ua.obs.payment.integration.*;
import ua.obs.payment.integration.authwire.*;
import ua.obs.payment.integration.accesswire.*;
import ua.obs.payment.integration.accountwire.*;
import ua.obs.payment.testsupport.TlsTestMaterial;
import ua.obs.payment.transport.PaymentWireMapper;
import ua.obs.payment.web.UahPaymentRequest;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Real PostgreSQL migrations/JPA and real REST/gRPC/mTLS, with controlled external services. */
@org.springframework.test.context.TestPropertySource(properties="obs.audit.relay-enabled=false")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.grpc.server.port=0", "payment.dispatch.enabled=false", "payment.anti-fraud.poll-interval-ms=3600000", "payment.standing-orders.poll-interval-ms=3600000", "management.tracing.enabled=false",
        "management.otlp.metrics.export.enabled=false", "payment.dispatch.lease-duration=PT1S"})
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class PaymentRuntimeIntegrationTest {
    private static final UUID USER = UUID.fromString("01991df1-1000-7000-8000-000000000001");
    private static final UUID PROFILE = UUID.fromString("01991df1-1000-7000-8000-000000000002");
    private static final UUID CLIENT = UUID.fromString("01991df1-1000-7000-8000-000000000003");
    private static final UUID OTHER_CLIENT = UUID.fromString("01991df1-1000-7000-8000-000000000004");
    private static final UUID SOURCE = UUID.fromString("01991df1-1000-7000-8000-000000000005");
    private static final UUID DESTINATION = UUID.fromString("01991df1-1000-7000-8000-000000000006");
    private static final String DELEGATED = "spiffe://obs.test/payment-consumer";
    private static final String AUTHORIZER = "spiffe://obs.test/signatures";
    private static final String BANK = "spiffe://obs.test/bank";
    private static final String PAYROLL = "spiffe://obs.test/payroll";
    private static final String BACKOFFICE = "spiffe://obs.test/backoffice";
    private static final UUID EMPLOYEE = UUID.fromString("6367c640-dd82-4640-a874-f912c7a2ee0e");
    private static final PostgreSQLContainer DATABASE = new PostgreSQLContainer("postgres:18-alpine");
    private static TlsTestMaterial pki;
    private static TlsTestMaterial.Leaf serverCertificate, clientCertificate, signerCertificate, bankCertificate, unknownCertificate, backofficeCertificate, payrollCertificate;
    private static Server dependencies;
    private static volatile boolean membership = true;
    private static volatile boolean permission = true;
    private static volatile boolean sourceAllowed = true;
    private static volatile boolean dependencyUnavailable = false;
    private static volatile String checkedCurrency;
    private static volatile String destinationCurrency = "UAH";
    private static volatile String destinationClient = CLIENT.toString();
    private static volatile String destinationEcho;
    private static volatile AccountStatus destinationStatus = AccountStatus.ACCOUNT_STATUS_ACTIVE;
    private static final List<ManagedChannel> channels = new ArrayList<>();
    static {
        try {
            DATABASE.start();
            pki = new TlsTestMaterial();
            serverCertificate = pki.leaf("server");
            clientCertificate = pki.leaf("client", DELEGATED);
            signerCertificate = pki.leaf("signer", AUTHORIZER);
            bankCertificate = pki.leaf("bank", BANK);
            unknownCertificate = pki.leaf("unknown", "spiffe://obs.test/unknown");
            backofficeCertificate = pki.leaf("backoffice", BACKOFFICE);
            payrollCertificate = pki.leaf("payroll", PAYROLL);
            var tls = GrpcSslContexts.forServer(serverCertificate.certificate().toFile(), serverCertificate.key().toFile())
                    .trustManager(pki.authority.toFile()).clientAuth(ClientAuth.REQUIRE).build();
            dependencies = NettyServerBuilder.forPort(0).sslContext(tls)
                    .addService(new AuthStub()).addService(new AccessStub()).addService(new AccountStub()).build().start();
        } catch (Exception ex) { throw new ExceptionInInitializerError(ex); }
    }
    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", DATABASE::getJdbcUrl);
        r.add("spring.datasource.username", DATABASE::getUsername);
        r.add("spring.datasource.password", DATABASE::getPassword);
        r.add("spring.ssl.bundle.pem.payment-server.keystore.certificate", () -> serverCertificate.certificate().toString());
        r.add("spring.ssl.bundle.pem.payment-server.keystore.private-key", () -> serverCertificate.key().toString());
        r.add("spring.ssl.bundle.pem.payment-server.truststore.certificate", () -> pki.authority.toString());
        for (String service : List.of("auth", "access", "account")) r.add("payment.dependencies." + service, () -> "localhost:" + dependencies.getPort());
        r.add("payment.dependencies.certificate", () -> clientCertificate.certificate().toString());
        r.add("payment.dependencies.private-key", () -> clientCertificate.key().toString());
        r.add("payment.dependencies.ca", () -> pki.authority.toString());
        r.add("payment.workloads.delegated-callers", () -> DELEGATED);
        r.add("payment.workloads.authorizers", () -> AUTHORIZER);
        r.add("payment.workloads.bank-updaters", () -> BANK);
        r.add("payment.workloads.backoffice-readers", () -> BACKOFFICE);
        r.add("payment.workloads.payroll-creators", () -> PAYROLL);
        r.add("payment.workloads.budget-readers", () -> "spiffe://obs.test/budget");
    }
    @org.springframework.beans.factory.annotation.Value("${local.server.port}") int httpPort;
    @Autowired org.springframework.grpc.server.lifecycle.GrpcServerLifecycle grpc;
    @Autowired PaymentOperations payments;
    @Autowired PaymentReads paymentReads;
    @Autowired PaymentDispatchStore dispatch;
    @Autowired PaymentCodec dispatchCodec;
    @Autowired StandingOrders dispatchOrders;
    @Autowired PaymentAccess access;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate sql;
    @Autowired org.springframework.transaction.PlatformTransactionManager auditTransactionManager;
    @MockitoBean BankGateway bank;
    @MockitoBean ua.obs.payment.integration.antifraud.PaymentRisk risk;
    @MockitoBean ua.obs.payment.integration.compliance.PaymentScreening screening;
    @Autowired ua.obs.payment.dispatch.PaymentRiskReviewer reviewer;
    private static final UUID ASSESSMENT = UUID.fromString("01991df1-1000-7000-8000-0000000000aa");
    private static ua.obs.payment.integration.antifraud.PaymentRisk.Assessment risk(String status) {
        return new ua.obs.payment.integration.antifraud.PaymentRisk.Assessment(ASSESSMENT, ua.obs.payment.integration.antifraud.PaymentRisk.Status.valueOf(status));
    }
    private final HttpClient http = HttpClient.newHttpClient();

    @BeforeEach
    void clean() {
        sql.execute("TRUNCATE payment.audit_outbox");
        sql.execute("TRUNCATE payment.payments CASCADE");
        sql.execute("TRUNCATE payment.beneficiaries CASCADE");
        sql.execute("TRUNCATE payment.payment_batches CASCADE");
        sql.execute("TRUNCATE payment.standing_orders CASCADE");
        sql.execute("TRUNCATE payment.contractors CASCADE");
        // Independent idempotency receipts are intentionally not cascaded by FK in some implementations.
        sql.execute("TRUNCATE payment.idempotency, payment.bank_events CASCADE");
        sql.execute("TRUNCATE payment.backoffice_read_audit");
        membership = permission = sourceAllowed = true;
        dependencyUnavailable = false;
        checkedCurrency = destinationEcho = null;
        destinationCurrency = "UAH"; destinationClient = CLIENT.toString(); destinationStatus = AccountStatus.ACCOUNT_STATUS_ACTIVE;
        reset(bank, risk, screening);
        when(risk.assess(any())).thenReturn(risk("CLEARED"));
    }
    @AfterAll
    static void close() throws Exception {
        for (var channel : channels) channel.shutdownNow().awaitTermination(5, TimeUnit.SECONDS);
        dependencies.shutdownNow().awaitTermination(5, TimeUnit.SECONDS);
        DATABASE.stop();
        pki.close();
    }

    @Test
    void auditSharesMutationTransactionPreservesVerifiedIdentityAndSurvivesDeniedRollback() throws Exception {
        var actor=access.authenticate("valid","rest");
        var created=payments.create(actor,"audit-created",valid("PRIVATE-DOCUMENT"));
        payments.create(actor,"audit-created",valid("PRIVATE-DOCUMENT"));
        assertThat(sql.queryForObject("SELECT count(*) FROM payment.audit_outbox",Long.class)).isEqualTo(1);
        String payload=sql.queryForObject("SELECT payload FROM payment.audit_outbox",String.class);
        var event=ua.obs.audit.api.v1.AuditEvent.newBuilder();
        com.google.protobuf.util.JsonFormat.parser().merge(payload,event);
        assertThat(event.getAction()).isEqualTo("PAYMENT_CREATED");
        assertThat(event.getActor().getId()).isEqualTo(USER.toString());
        assertThat(event.getActor().getProfileId()).isEqualTo(PROFILE.toString());
        assertThat(event.getAccess().getSessionId()).isEqualTo(actor.sessionId().toString());
        assertThat(event.getResource().getRevision()).isEqualTo(created.revision());
        assertThat(payload).doesNotContain("PRIVATE-DOCUMENT","valid",valid("PRIVATE-DOCUMENT").beneficiary().account());
        assertThatThrownBy(() -> payments.replace(actor,"audit-stale",created.id(),99,valid("REPLACEMENT")))
                .hasMessage("REVISION_CONFLICT");
        assertThat(sql.queryForObject("SELECT count(*) FROM payment.audit_outbox WHERE payload::jsonb->>'reasonCode'='REVISION_CONFLICT'",Long.class)).isEqualTo(1);
        membership=false;
        assertThatThrownBy(() -> payments.create(actor,"audit-denied",valid("DENIED"))).hasMessage("ACCESS_DENIED");
        assertThat(sql.queryForObject("SELECT count(*) FROM payment.audit_outbox WHERE payload::jsonb->>'outcome'='AUDIT_OUTCOME_DENIED'",Long.class)).isEqualTo(1);
        membership=true;
        long before=sql.queryForObject("SELECT count(*) FROM payment.audit_outbox",Long.class);
        assertThatThrownBy(() -> new org.springframework.transaction.support.TransactionTemplate(auditTransactionManager).executeWithoutResult(tx -> {
            payments.create(actor,"audit-rolled-back",valid("ROLLBACK"));
            throw new IllegalStateException("BUSINESS_ROLLBACK");
        })).hasMessage("BUSINESS_ROLLBACK");
        assertThat(sql.queryForObject("SELECT count(*) FROM payment.audit_outbox",Long.class)).isEqualTo(before);
        assertThat(sql.queryForObject("SELECT count(*) FROM payment.payments",Long.class)).isEqualTo(1);
    }

    @Test
    void uahFormCreatesValidatedIdempotentDraftsForThreeCategories() throws Exception {
        var date = LocalDate.now(ZoneId.of("Europe/Kyiv"));
        var form = new UahPaymentRequest(PaymentCategory.COUNTERPARTY, SOURCE, null, date, "UAH-1", null,
                TransferPriority.URGENT, "UAH", "980", new java.math.BigDecimal("1000.00"), valid("UAH-1").beneficiary(),
                "Оплата послуг", true, 20, List.of());
        var response = request("POST", "/api/v1/payments/uah", "valid", "uah-create", form);
        assertThat(response.statusCode()).as(response.body()).isEqualTo(201);
        var created = json.readValue(response.body(), PaymentSnapshot.class);
        assertThat(created.state()).isEqualTo(PaymentState.DRAFT);
        assertThat(created.data().domestic().vatAmountMinor()).isEqualTo(16667);
        assertThat(created.data().valueDate()).isEqualTo(date);
        assertThat(request("POST", "/api/v1/payments/uah", "valid", "uah-create", form).body()).isEqualTo(response.body());
        var budget = new UahPaymentRequest(PaymentCategory.BUDGET, SOURCE, null, date, "BUDGET-1", null,
                TransferPriority.STANDARD, "UAH", "980", java.math.BigDecimal.TEN, form.beneficiary(),
                "Сплата податку", false, null, List.of(new TaxInfo("101", "Податок за жовтень")));
        assertThat(request("POST", "/api/v1/payments/uah", "valid", "uah-budget", budget).statusCode()).isEqualTo(201);
        var own = new UahPaymentRequest(PaymentCategory.OWN_ACCOUNTS, SOURCE, DESTINATION, date, "OWN-1", null,
                TransferPriority.STANDARD, "UAH", "980", java.math.BigDecimal.TEN, null, "Переказ власних коштів", false, null, List.of());
        var ownResponse = request("POST", "/api/v1/payments/uah", "valid", "uah-own", own);
        assertThat(ownResponse.statusCode()).as(ownResponse.body()).isEqualTo(201);
        var ownSnapshot = json.readValue(ownResponse.body(), PaymentSnapshot.class);
        assertThat(ownSnapshot.data().beneficiary().account()).isEqualTo("UA713223130000026000999010090");
        var original = ownSnapshot.data();
        var redirected = new PaymentData(original.type(), original.sourceAccountId(), original.destinationAccountId(), original.documentNumber(),
                original.documentDate(), original.valueDate(), original.amountMinor(), original.currency(), original.purpose(),
                new Party("UA023223130000000000000000029", "ТОВ Інший рахунок", null, null, null, "UA", null),
                original.taxes(), null, null, null, null, original.domestic());
        var changed = payments.replace(new PaymentActor(USER, PROFILE, CLIENT, "valid", DELEGATED), "uah-own-change",
                ownSnapshot.id(), ownSnapshot.revision(), redirected);
        assertThat(request("POST", "/api/v1/payments/" + changed.id() + "/ready", "valid", "uah-own-ready",
                Map.of("expectedRevision", changed.revision())).statusCode()).isEqualTo(422);
        assertThat(sql.queryForObject("select count(*) from payment.dispatch_outbox", Long.class)).isZero();
        sourceAllowed = false;
        assertThat(request("POST", "/api/v1/payments/uah", "valid", "uah-denied", form).statusCode()).isEqualTo(422);
        membership = false;
        assertThat(request("POST", "/api/v1/payments/uah", "valid", "uah-create", form).statusCode()).isEqualTo(403);
        verifyNoInteractions(bank);
    }

    @Test
    void uahGrpcCreatesFullDraftAndRejectsMissingDomesticFields() throws Exception {
        var legacy = valid("GRPC-UAH");
        var data = new PaymentData(legacy.type(), legacy.sourceAccountId(), null, legacy.documentNumber(), legacy.documentDate(), null,
                legacy.amountMinor(), legacy.currency(), legacy.purpose(), legacy.beneficiary(), List.of(), null, null, null, null,
                new DomesticDetails(PaymentCategory.COUNTERPARTY, TransferPriority.STANDARD, "980", false, null, null));
        var delegated = stub(clientCertificate);
        var command = ua.obs.payment.api.v1.CreatePaymentRequest.newBuilder().setCorporateContextToken("valid")
                .setIdempotencyKey("grpc-uah").setData(PaymentWireMapper.data(data)).build();
        var result = delegated.createUahPayment(command);
        assertThat(result.getState()).isEqualTo(ua.obs.payment.api.v1.PaymentState.PAYMENT_STATE_DRAFT);
        assertThat(result.getData().getDomestic().getVatIncluded()).isFalse();
        assertThat(result.getData().hasValueDate()).isTrue();
        assertThat(delegated.createUahPayment(command)).isEqualTo(result);
        assertThatThrownBy(() -> delegated.createUahPayment(command.toBuilder().setIdempotencyKey("bad-uah")
                .setData(command.getData().toBuilder().clearDomestic()).build())).isInstanceOfSatisfying(StatusRuntimeException.class,
                        failure -> assertThat(failure.getStatus().getCode()).isEqualTo(Status.Code.FAILED_PRECONDITION));
    }

    @Test
    void payrollDraftIsDurableIdempotentScopedAndNeverQueued() throws Exception {
        ua.obs.payment.api.v1.PaymentServiceGrpc.PaymentServiceBlockingStub payroll = stub(payrollCertificate);
        ua.obs.payment.api.v1.CreatePayrollDraftRequest command = payrollRequest("SALARY");
        ua.obs.payment.api.v1.Payment created = payroll.createPayrollDraft(command);
        assertThat(created.getState()).isEqualTo(ua.obs.payment.api.v1.PaymentState.PAYMENT_STATE_DRAFT);
        assertThat(created.getRevision()).isEqualTo(1);
        assertThat(payroll.createPayrollDraft(command)).isEqualTo(created);
        assertThat(payroll.readPayrollDraft(ua.obs.payment.api.v1.ReadPayrollDraftRequest.newBuilder()
                .setClientId(CLIENT.toString()).setPaymentId(created.getId()).build())).isEqualTo(created);
        assertThatThrownBy(() -> payroll.readPayrollDraft(ua.obs.payment.api.v1.ReadPayrollDraftRequest.newBuilder()
                .setClientId(OTHER_CLIENT.toString()).setPaymentId(created.getId()).build()))
                .isInstanceOfSatisfying(StatusRuntimeException.class, failure -> assertThat(failure.getStatus().getCode()).isEqualTo(Status.Code.NOT_FOUND));
        assertThatThrownBy(() -> payroll.createPayrollDraft(command.toBuilder()
                .setData(command.getData().toBuilder().setAmountMinor(999L)).build()))
                .isInstanceOfSatisfying(StatusRuntimeException.class, failure -> assertThat(failure.getStatus().getCode()).isEqualTo(Status.Code.ABORTED));
        assertThatThrownBy(() -> payroll.createPayrollDraft(command.toBuilder().setIdempotencyKey(UUID.randomUUID().toString()).build()))
                .isInstanceOfSatisfying(StatusRuntimeException.class, failure -> assertThat(failure.getStatus().getCode()).isEqualTo(Status.Code.ABORTED));
        assertThat(sql.queryForObject("select count(*) from payment.payments", Long.class)).isEqualTo(1);
        assertThat(sql.queryForObject("select count(*) from payment.dispatch_outbox", Long.class)).isZero();
        assertThat(sql.queryForObject("select workload from payment.payroll_draft_sources", String.class)).isEqualTo(PAYROLL);
        verifyNoInteractions(bank);
    }

    @Test
    void payrollConcurrentRetriesProduceOneDraft() throws Exception {
        ua.obs.payment.api.v1.PaymentServiceGrpc.PaymentServiceBlockingStub payroll = stub(payrollCertificate);
        ua.obs.payment.api.v1.CreatePayrollDraftRequest command = payrollRequest("CONCURRENT");
        try (ExecutorService executor = Executors.newFixedThreadPool(6)) {
            List<Future<ua.obs.payment.api.v1.Payment>> results = new ArrayList<>();
            for (int index = 0; index < 6; index++) results.add(executor.submit(() -> payroll.createPayrollDraft(command)));
            Set<String> identifiers = new HashSet<>();
            for (Future<ua.obs.payment.api.v1.Payment> result : results) identifiers.add(result.get(15, TimeUnit.SECONDS).getId());
            assertThat(identifiers).hasSize(1);
        }
        assertThat(sql.queryForObject("select count(*) from payment.payments", Long.class)).isEqualTo(1);
        assertThat(sql.queryForObject("select count(*) from payment.idempotency", Long.class)).isEqualTo(1);
    }

    @Test
    void payrollSourceOwnershipAndRestrictedInstructionAreChecked() throws Exception {
        ua.obs.payment.api.v1.PaymentServiceGrpc.PaymentServiceBlockingStub payroll = stub(payrollCertificate);
        ua.obs.payment.api.v1.CreatePayrollDraftRequest command = payrollRequest("FOREIGN");
        destinationClient = OTHER_CLIENT.toString();
        assertThatThrownBy(() -> payroll.createPayrollDraft(command))
                .isInstanceOfSatisfying(StatusRuntimeException.class, failure -> assertThat(failure.getStatus().getCode()).isEqualTo(Status.Code.PERMISSION_DENIED));
        destinationClient = CLIENT.toString();
        destinationStatus = AccountStatus.ACCOUNT_STATUS_BLOCKED;
        assertThatThrownBy(() -> payroll.createPayrollDraft(command))
                .isInstanceOfSatisfying(StatusRuntimeException.class, failure -> assertThat(failure.getStatus().getCode()).isEqualTo(Status.Code.PERMISSION_DENIED));
        destinationStatus = AccountStatus.ACCOUNT_STATUS_ACTIVE;
        assertThatThrownBy(() -> payroll.createPayrollDraft(command.toBuilder().setData(command.getData().toBuilder()
                .setType(ua.obs.payment.api.v1.PaymentType.PAYMENT_TYPE_SWIFT)).build()))
                .isInstanceOfSatisfying(StatusRuntimeException.class, failure -> assertThat(failure.getStatus().getCode()).isEqualTo(Status.Code.INVALID_ARGUMENT));
        assertThatThrownBy(() -> payroll.createPayrollDraft(command.toBuilder().setKind(
                ua.obs.payment.api.v1.PayrollPaymentKind.PAYROLL_PAYMENT_KIND_UNSPECIFIED).build()))
                .isInstanceOfSatisfying(StatusRuntimeException.class, failure -> assertThat(failure.getStatus().getCode()).isEqualTo(Status.Code.INVALID_ARGUMENT));
        assertThat(sql.queryForObject("select count(*) from payment.payments", Long.class)).isZero();
    }

    @Test
    void payrollWorkloadCannotAuthorizeSubmitOrReadUserPayments() throws Exception {
        ua.obs.payment.api.v1.PaymentServiceGrpc.PaymentServiceBlockingStub payroll = stub(payrollCertificate);
        ua.obs.payment.api.v1.CreatePayrollDraftRequest command = payrollRequest("ISOLATED");
        ua.obs.payment.api.v1.Payment created = payroll.createPayrollDraft(command);
        assertThatThrownBy(() -> payroll.authorizePayment(ua.obs.payment.api.v1.AuthorizePaymentRequest.newBuilder()
                .setClientId(CLIENT.toString()).setPaymentId(created.getId()).setExpectedRevision(1)
                .setContentHash(created.getContentHash()).setAuthorizationReference("cannot-sign").setIdempotencyKey("cannot-sign").build()))
                .isInstanceOfSatisfying(StatusRuntimeException.class, failure -> assertThat(failure.getStatus().getCode()).isEqualTo(Status.Code.PERMISSION_DENIED));
        assertThatThrownBy(() -> payroll.submitPayment(ua.obs.payment.api.v1.PaymentMutationRequest.newBuilder()
                .setCorporateContextToken("valid").setPaymentId(created.getId()).setExpectedRevision(1).setIdempotencyKey("cannot-send").build()))
                .isInstanceOfSatisfying(StatusRuntimeException.class, failure -> assertThat(failure.getStatus().getCode()).isEqualTo(Status.Code.PERMISSION_DENIED));
        assertThatThrownBy(() -> stub(clientCertificate).createPayrollDraft(command))
                .isInstanceOfSatisfying(StatusRuntimeException.class, failure -> assertThat(failure.getStatus().getCode()).isEqualTo(Status.Code.PERMISSION_DENIED));
        PaymentSnapshot userPayment = payments.create(access.authenticate("valid", "rest"), "user-owned", valid("USER"));
        assertThatThrownBy(() -> payroll.readPayrollDraft(ua.obs.payment.api.v1.ReadPayrollDraftRequest.newBuilder()
                .setClientId(CLIENT.toString()).setPaymentId(userPayment.id().toString()).build()))
                .isInstanceOfSatisfying(StatusRuntimeException.class, failure -> assertThat(failure.getStatus().getCode()).isEqualTo(Status.Code.NOT_FOUND));
    }

    private static ua.obs.payment.api.v1.CreatePayrollDraftRequest payrollRequest(String number) {
        return ua.obs.payment.api.v1.CreatePayrollDraftRequest.newBuilder().setClientId(CLIENT.toString())
                .setIdempotencyKey(UUID.randomUUID().toString()).setSourceProjectId(UUID.randomUUID().toString())
                .setSourceRunId(UUID.randomUUID().toString()).setSourceLineId(UUID.randomUUID().toString())
                .setKind(ua.obs.payment.api.v1.PayrollPaymentKind.PAYROLL_PAYMENT_KIND_PAYROLL_SALARY)
                .setData(PaymentWireMapper.data(valid(number))).build();
    }

    @Test
    void restAndGrpcCompleteAuthorizedDispatchAndBankCallback() throws Exception {
        var createdResponse = request("POST", "/api/v1/payments", "valid", "create-1", Map.of("data", valid("PAY-1")));
        assertThat(createdResponse.statusCode()).isEqualTo(201);
        PaymentSnapshot created = json.readValue(createdResponse.body(), PaymentSnapshot.class);
        assertThat(created.id().version()).isEqualTo(7);
        assertThat(created.state()).isEqualTo(PaymentState.DRAFT);
        assertThat(request("POST", "/api/v1/payments", "valid", "create-1", Map.of("data", valid("PAY-1"))).body()).isEqualTo(createdResponse.body());
        assertThat(request("POST", "/api/v1/payments", "valid", "create-1", Map.of("data", valid("CHANGED"))).statusCode()).isEqualTo(409);
        var actor = access.authenticate("valid", "rest");
        var ready = payments.ready(actor, "ready-1", created.id(), created.revision());
        assertThat(ready.state()).isEqualTo(PaymentState.READY);
        assertThat(request("POST", "/api/v1/payments/" + created.id() + "/submit", "valid", "submit-denied",
                Map.of("expectedRevision", ready.revision())).statusCode()).isEqualTo(409);
        var signer = stub(signerCertificate);
        var authorized = signer.authorizePayment(ua.obs.payment.api.v1.AuthorizePaymentRequest.newBuilder()
                .setClientId(CLIENT.toString()).setPaymentId(created.id().toString()).setExpectedRevision(ready.revision())
                .setContentHash(ready.contentHash()).setAuthorizationReference("signature-bundle-1").setIdempotencyKey("authorize-1").build());
        assertThat(authorized.getState()).isEqualTo(ua.obs.payment.api.v1.PaymentState.PAYMENT_STATE_AUTHORIZED);
        var queued = payments.submit(actor, "submit-1", created.id(), authorized.getRevision());
        assertThat(queued.state()).isEqualTo(PaymentState.QUEUED);
        var claim = dispatch.claim().orElseThrow();
        assertThat(claim.payment().state()).isEqualTo(PaymentState.SENDING);
        assertThat(claim.payment().contentHash()).isEqualTo(ready.contentHash());
        when(bank.send(any())).thenReturn(new BankResult(true, "BANK-1", "ACCEPTED", false));
        assertThat(dispatch.complete(claim, bank.send(claim.payment()))).isTrue();
        var inBank = paymentReads.get(actor, created.id());
        assertThat(inBank.state()).isEqualTo(PaymentState.IN_BANK);
        var callback = ua.obs.payment.api.v1.UpdateBankStatusRequest.newBuilder().setClientId(CLIENT.toString())
                .setPaymentId(created.id().toString()).setBankPaymentId("BANK-1")
                .setState(ua.obs.payment.api.v1.PaymentState.PAYMENT_STATE_EXECUTED).setEventId("event-1").build();
        var executed = stub(bankCertificate).updateBankStatus(callback);
        assertThat(executed.getState()).isEqualTo(ua.obs.payment.api.v1.PaymentState.PAYMENT_STATE_EXECUTED);
        assertThat(stub(bankCertificate).updateBankStatus(callback)).isEqualTo(executed);
        assertThatThrownBy(() -> stub(bankCertificate).updateBankStatus(callback.toBuilder().setEventId("event-regress")
                .setState(ua.obs.payment.api.v1.PaymentState.PAYMENT_STATE_REJECTED).build())).isInstanceOf(StatusRuntimeException.class);
        assertThatThrownBy(() -> stub(bankCertificate).updateBankStatus(callback.toBuilder()
                .setState(ua.obs.payment.api.v1.PaymentState.PAYMENT_STATE_REJECTED).build())).isInstanceOf(StatusRuntimeException.class);
        var read = stub(clientCertificate).readPayment(ua.obs.payment.api.v1.ReadPaymentRequest.newBuilder()
                .setCorporateContextToken("valid").setPaymentId(created.id().toString()).build());
        assertThat(read).isEqualTo(executed);
        assertThat(paymentReads.history(actor, created.id(), 0, 100)).extracting(PaymentHistory::toState)
                .contains(PaymentState.DRAFT, PaymentState.READY, PaymentState.AUTHORIZED, PaymentState.QUEUED,
                        PaymentState.SENDING, PaymentState.IN_BANK, PaymentState.EXECUTED);
        assertThat(sql.queryForObject("select count(*) from payment.dispatch_outbox", Long.class)).isEqualTo(1);
    }

    @Test
    void deniesCrossTenantRevokedMembershipMissingAuthAndUnavailableDependencies() throws Exception {
        var actor = access.authenticate("valid", "rest");
        var created = payments.create(actor, "scope", valid("SCOPE"));
        assertThat(request("GET", "/api/v1/payments/" + created.id(), "other", null, null).statusCode()).isEqualTo(404);
        assertThat(request("GET", "/api/v1/payments", null, null, null).statusCode()).isEqualTo(401);
        membership = false;
        assertThat(request("GET", "/api/v1/payments/" + created.id(), "valid", null, null).statusCode()).isEqualTo(403);
        membership = true;
        permission = false;
        assertThat(request("GET", "/api/v1/payments/" + created.id(), "valid", null, null).statusCode()).isEqualTo(403);
        permission = true;
        dependencyUnavailable = true;
        assertThat(request("GET", "/api/v1/payments", "valid", null, null).statusCode()).isEqualTo(503);
    }

    @Test
    void workloadRolesCannotAuthorizeOrUpdateAndHashBindingRejectsTampering() throws Exception {
        var actor = access.authenticate("valid", "rest");
        var created = payments.create(actor, "roles", valid("ROLES"));
        var ready = payments.ready(actor, "roles-ready", created.id(), created.revision());
        var request = ua.obs.payment.api.v1.AuthorizePaymentRequest.newBuilder().setClientId(CLIENT.toString())
                .setPaymentId(created.id().toString()).setExpectedRevision(ready.revision()).setContentHash(ready.contentHash())
                .setAuthorizationReference("auth-roles").setIdempotencyKey("roles-auth").build();
        assertThatThrownBy(() -> stub(clientCertificate).authorizePayment(request)).isInstanceOfSatisfying(StatusRuntimeException.class,
                e -> assertThat(e.getStatus().getCode()).isEqualTo(Status.Code.PERMISSION_DENIED));
        assertThatThrownBy(() -> stub(unknownCertificate).readPayment(ua.obs.payment.api.v1.ReadPaymentRequest.newBuilder()
                .setCorporateContextToken("valid").setPaymentId(created.id().toString()).build()))
                .isInstanceOfSatisfying(StatusRuntimeException.class, e -> assertThat(e.getStatus().getCode()).isEqualTo(Status.Code.PERMISSION_DENIED));
        assertThatThrownBy(() -> stub(signerCertificate).authorizePayment(request.toBuilder().setContentHash("0".repeat(64)).build()))
                .isInstanceOf(StatusRuntimeException.class);
        assertThat(paymentReads.get(actor, created.id()).state()).isEqualTo(PaymentState.READY);
    }

    @Test
    void concurrentCreateAndUpdatesHaveOneDurableEffect() throws Exception {
        var actor = access.authenticate("valid", "rest");
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var tasks = new ArrayList<Callable<PaymentSnapshot>>();
            for (int i=0; i<6; i++) tasks.add(() -> payments.create(actor, "same-concurrent", valid("CONCURRENT")));
            var results = workers.invokeAll(tasks);
            var created = results.getFirst().get();
            for (var result : results) assertThat(result.get()).isEqualTo(created);
            assertThat(sql.queryForObject("select count(*) from payment.payments", Long.class)).isEqualTo(1);
            var edits = List.<Callable<String>>of(
                    () -> replaceResult(actor, created, "edit-a", "CONC-A"),
                    () -> replaceResult(actor, created, "edit-b", "CONC-B"));
            var revisions = workers.invokeAll(edits);
            assertThat(List.of(revisions.get(0).get(), revisions.get(1).get())).containsExactlyInAnyOrder("OK", "REVISION_CONFLICT");
        }
    }

    @Test
    void validationAndReadsCompleteWhileAnotherTransactionHoldsPaymentWriteLock() throws Exception {
        var actor = access.authenticate("valid", "rest");
        var created = payments.create(actor, "read-concurrent", valid("READ-CONCURRENT"));
        var locked = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var transaction = new org.springframework.transaction.support.TransactionTemplate(auditTransactionManager);
        transaction.setTimeout(20);
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var writer = workers.submit(() -> transaction.executeWithoutResult(tx -> {
                sql.queryForObject("select payment_id from payment.payments where payment_id=? for update",
                        UUID.class, created.id());
                locked.countDown();
                try {
                    if (!release.await(15, TimeUnit.SECONDS)) throw new IllegalStateException("WRITE_LOCK_NOT_RELEASED");
                } catch (InterruptedException exception) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(exception);
                }
            }));
            try {
                assertThat(locked.await(5, TimeUnit.SECONDS)).as("writer acquired payment row lock").isTrue();
                var reader = workers.submit(() -> {
                    assertThat(paymentReads.validate(actor, created.id(), created.revision()).valid()).isTrue();
                    assertThat(paymentReads.get(actor, created.id())).isEqualTo(created);
                    assertThat(paymentReads.list(actor, null, 0, 50).payments()).containsExactly(created);
                    assertThat(paymentReads.history(actor, created.id(), 0, 50)).hasSize(1);
                });
                reader.get(5, TimeUnit.SECONDS);
                assertThat(release.getCount()).as("reads completed before the writer released its lock").isEqualTo(1);
            } finally {
                release.countDown();
                writer.get(5, TimeUnit.SECONDS);
            }
        }
        assertThat(paymentReads.get(actor, created.id())).isEqualTo(created);
    }

    @Test
    void expiredLeaseRejectsStaleCompletionAndRecoveryRetainsSamePaymentId() throws Exception {
        var actor = access.authenticate("valid", "rest");
        var queued = queued(actor, "LEASE");
        var first = dispatch.claim().orElseThrow();
        sql.update("update payment.dispatch_outbox set lease_until = now() - interval '1 second'");
        var recovered = dispatch.claim().orElseThrow();
        assertThat(recovered.payment().id()).isEqualTo(first.payment().id());
        assertThat(recovered.leaseToken()).isNotEqualTo(first.leaseToken());
        assertThat(dispatch.complete(first, new BankResult(true, "STALE", "ACCEPTED", false))).isFalse();
        assertThat(dispatch.complete(recovered, new BankResult(true, "RECOVERED", "ACCEPTED", false))).isTrue();
        assertThat(paymentReads.get(actor, queued.id()).bankPaymentId()).isEqualTo("RECOVERED");
    }

    @Test
    void retriesAndFutureDatesNeverDispatchEarlyAndSourceDenialsBlockReady() {
        var actor = access.authenticate("valid", "rest");
        var created = payments.create(actor, "account-denied", valid("DENIED"));
        sourceAllowed = false;
        assertThat(paymentReads.validate(actor, created.id(), created.revision()).valid()).isFalse();
        assertThatThrownBy(() -> payments.ready(actor, "denied-ready", created.id(), created.revision())).isInstanceOf(PaymentProblem.class);
        assertThat(paymentReads.get(actor, created.id()).state()).isEqualTo(PaymentState.DRAFT);
        sourceAllowed = true;
        var data = valid("FUTURE");
        var future = new PaymentData(data.type(), data.sourceAccountId(), null, data.documentNumber(),
                LocalDate.now(ZoneId.of("Europe/Kyiv")).plusDays(2), LocalDate.now(ZoneId.of("Europe/Kyiv")).plusDays(2),
                data.amountMinor(), data.currency(), data.purpose(), data.beneficiary(), List.of(), null, null, null);
        var draft = payments.create(actor, "future", future);
        var ready = payments.ready(actor, "future-ready", draft.id(), draft.revision());
        var authorized = payments.authorize(CLIENT, draft.id(), ready.revision(), ready.contentHash(), "future-signature", "future-auth", AUTHORIZER);
        payments.submit(actor, "future-send", draft.id(), authorized.revision());
        assertThat(dispatch.claim()).isEmpty();
    }

    private static Map<String, Object> recipient(String account, String name) {
        return Map.of("type", "DOMESTIC", "beneficiary", Map.of("account", account, "name", name, "taxId", "12345678", "bankCode", "322313", "bankName", "Bank", "country", "UA", "type", "U"));
    }

    @Test
    void recipientsAreValidatedSearchedVersionedAndIsolatedByCompany() throws Exception {
        var base = "/api/v1/payments/beneficiaries";
        var created = request("POST", base, "valid", null, Map.of("label", "Оренда 100%", "details", recipient("ua71 3223 1300 0002 6000 9990 1009 0", " ТОВ Партнер ")));
        assertThat(created.statusCode()).as(created.body()).isEqualTo(201);
        var entry = json.readValue(created.body(), Beneficiary.class);
        assertThat(entry.details().beneficiary().account()).isEqualTo("UA713223130000026000999010090");
        assertThat(entry.details().beneficiary().name()).isEqualTo("ТОВ Партнер"); assertThat(entry.requisitesChangedAt()).isNull();
        assertThat(request("POST", base, "valid", null, Map.of("details", recipient("UA713223130000026000999010090", "Інша назва"))).body()).contains("BENEFICIARY_ALREADY_EXISTS");
        var wrong = request("POST", base, "valid", null, Map.of("details", recipient("UA723223130000026000999010090", "Помилка")));
        assertThat(wrong.statusCode()).isEqualTo(422); assertThat(wrong.body()).contains("INVALID_UA_IBAN").doesNotContain("sourceAccountId", "purpose");
        for (var query : List.of("партнер", "100%25", "UA71%203223", "12345678", "")) {
            var found = json.readValue(request("GET", base + "?query=" + java.net.URLEncoder.encode(java.net.URLDecoder.decode(query, java.nio.charset.StandardCharsets.UTF_8), java.nio.charset.StandardCharsets.UTF_8), "valid", null, null).body(), BeneficiaryPage.class);
            assertThat(found.items()).as(query).hasSize(1);
        }
        assertThat(request("GET", base + "?query=1_0", "valid", null, null).body()).contains("\"items\":[]");
        assertThat(request("GET", base + "/" + entry.id(), "other", null, null).statusCode()).isEqualTo(404);
        var moved = Map.of("expectedRevision", entry.revision(), "label", "Оренда", "details", recipient("UA023223130000000000000000029", "ТОВ Партнер"));
        var replaced = json.readValue(request("PUT", base + "/" + entry.id(), "valid", null, moved).body(), Beneficiary.class);
        assertThat(replaced.revision()).isEqualTo(entry.revision() + 1); assertThat(replaced.requisitesChangedBy()).isEqualTo(USER);
        assertThat(request("PUT", base + "/" + entry.id(), "valid", null, moved).body()).contains("REVISION_CONFLICT");
        var changes = request("GET", base + "/" + entry.id() + "/history", "valid", null, null).body();
        assertThat(changes).contains("UA713223130000026000999010090", "UA023223130000000000000000029");
        assertThat(request("DELETE", base + "/" + entry.id() + "?expectedRevision=" + replaced.revision(), "valid", null, null).statusCode()).isEqualTo(204);
        assertThat(request("GET", base + "/" + entry.id(), "valid", null, null).statusCode()).isEqualTo(404);
        assertThat(sql.queryForList("SELECT payload FROM payment.audit_outbox", String.class)).anySatisfy(payload -> assertThat(payload).contains("BENEFICIARY_DELETED"))
                .allSatisfy(payload -> assertThat(payload).doesNotContain("UA713223130000026000999010090", "Партнер"));
        permission = false;
        assertThat(request("GET", base, "valid", null, null).statusCode()).isEqualTo(403);
        assertThat(request("POST", base, "valid", null, Map.of("details", recipient("UA713223130000026000999010090", "Name"))).statusCode()).isEqualTo(403);
    }

    private HttpResponse<String> upload(String query, String key, String csv) throws Exception {
        var builder = HttpRequest.newBuilder(URI.create("http://localhost:" + httpPort + "/api/v1/payments/batches/import?" + query)).header("Authorization", "Bearer valid").header("Content-Type", "text/csv");
        if (key != null) builder.header("Idempotency-Key", key);
        return http.send(builder.POST(HttpRequest.BodyPublishers.ofString(csv)).build(), HttpResponse.BodyHandlers.ofString());
    }
    private static String csv(int payments) {
        var text = new StringBuilder("documentNo;documentDate;payerIban;amount;purpose;payeeAccount;payeeName;payeeIdCode;payeeBankName\n");
        for (int i = 1; i <= payments; i++) text.append("CSV-").append(i).append(";26.12.2026;UA023223130000000000000000029;").append(i).append(",50;Оплата ").append(i).append(";UA713223130000026000999010090;ТОВ Партнер;12345678;Банк\n");
        return text.toString();
    }

    @Test
    void importedFileBecomesOneBatchAndCannotBeImportedTwice() throws Exception {
        String file = csv(2) + "CSV-3;26.12.2026;UA023223130000000000000000029;x;Оплата;UA713223130000026000999010090;ТОВ;12345678;Банк\n" + "CSV-1;26.12.2026;UA023223130000000000000000029;5;Оплата;UA713223130000026000999010090;ТОВ;12345678;Банк\n";
        var preview = json.readValue(upload("type=DOMESTIC&name=File&dryRun=true", null, file).body(), PaymentImport.class);
        assertThat(preview.batchId()).isNull(); assertThat(preview.imported()).isEqualTo(2); assertThat(preview.invalid()).isEqualTo(1); assertThat(preview.duplicates()).isEqualTo(1);
        assertThat(sql.queryForObject("select count(*) from payment.payments", Long.class)).isZero();
        var response = upload("type=DOMESTIC&name=File", "file-1", file);
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        var imported = json.readValue(response.body(), PaymentImport.class);
        assertThat(imported.rows()).extracting(PaymentImport.Row::status).containsExactly(PaymentImport.Status.IMPORTED, PaymentImport.Status.IMPORTED, PaymentImport.Status.INVALID, PaymentImport.Status.DUPLICATE);
        assertThat(json.readValue(upload("type=DOMESTIC&name=File", "file-1", file).body(), PaymentImport.class)).isEqualTo(imported);
        assertThat(upload("type=DOMESTIC&name=File", "file-1", csv(1)).statusCode()).isEqualTo(409);
        var again = json.readValue(upload("type=DOMESTIC&name=Again", "file-2", csv(2)).body(), PaymentImport.class);
        assertThat(again.duplicates()).isEqualTo(2); assertThat(again.batchId()).isNull();
        assertThat(sql.queryForObject("select count(*) from payment.payments", Long.class)).isEqualTo(2);
        var batch = json.readValue(request("GET", "/api/v1/payments/batches/" + imported.batchId(), "valid", null, null).body(), PaymentBatch.class);
        assertThat(batch.totals()).containsExactly(new BatchTotal(PaymentState.DRAFT, "UAH", 2, "400"));
        assertThat(request("GET", "/api/v1/payments/batches/" + imported.batchId(), "other", null, null).statusCode()).isEqualTo(404);
        assertThat(upload("type=DOMESTIC&name=File", "file-3", "documentNo;amount\n1;2").body()).contains("COLUMN_REQUIRED");
        assertThat(upload("type=DOMESTIC&name=File", "file-4", csv(1).replace("payeeName", "payeName")).body()).contains("UNKNOWN_COLUMN");
        assertThat(upload("type=DOMESTIC&name=File", null, csv(1)).statusCode()).isEqualTo(400);
        permission = false;
        assertThat(upload("type=DOMESTIC&name=File", "file-5", csv(1)).statusCode()).isEqualTo(403);
    }

    @Autowired StandingOrders orders;
    @Autowired ua.obs.payment.dispatch.StandingOrderRunner runner;
    private static LocalDate today() { return LocalDate.now(ZoneId.of("Europe/Kyiv")); }
    private static StandingOrderData rent(int months) {
        return new StandingOrderData(StandingOrderDataTest.template(null, "RENT"), new StandingOrderSchedule(StandingOrderSchedule.Cadence.MONTHLY, 1, today(), today().plusMonths(months - 1), StandingOrderSchedule.NonWorkingDay.SAME));
    }
    private StandingOrder active(PaymentActor actor, String key, int months) throws Exception {
        var draft = orders.create(actor, key, "Оренда", rent(months)); var ready = orders.ready(actor, draft.id(), draft.revision());
        var signer = ua.obs.payment.api.v1.PaymentStandingOrderServiceGrpc.newBlockingStub(stub(signerCertificate).getChannel()).withDeadlineAfter(10, TimeUnit.SECONDS);
        var command = ua.obs.payment.api.v1.AuthorizeStandingOrderRequest.newBuilder().setClientId(CLIENT.toString()).setStandingOrderId(draft.id().toString())
                .setExpectedRevision(ready.revision()).setContentHash(ready.contentHash()).setAuthorizationReference("signed-" + key).build();
        var authorized = signer.authorizeStandingOrder(command);
        assertThat(signer.authorizeStandingOrder(command)).isEqualTo(authorized);
        return orders.activate(actor, draft.id(), authorized.getRevision());
    }

    @Test
    void signedOrderCreatesItsPaymentOnceAndPassesTheUsualChecks() throws Exception {
        destinationClient = CLIENT.toString();
        var actor = access.authenticate("valid", "rest");
        var created = request("POST", "/api/v1/payments/standing-orders", "valid", "order-rest", Map.of("name", "Оренда", "data", rent(3)));
        assertThat(created.statusCode()).as(created.body()).isEqualTo(201);
        var draft = json.readValue(created.body(), StandingOrder.class);
        assertThat(draft.totalPayments()).isEqualTo(3); assertThat(draft.totalAmountMinor()).isEqualTo("450000");
        assertThatThrownBy(() -> orders.activate(actor, draft.id(), draft.revision())).hasMessage("INVALID_STANDING_ORDER_STATE");
        assertThat(request("GET", "/api/v1/payments/standing-orders/" + draft.id(), "other", null, null).statusCode()).isEqualTo(404);
        var delegate = ua.obs.payment.api.v1.PaymentStandingOrderServiceGrpc.newBlockingStub(stub(clientCertificate).getChannel()).withDeadlineAfter(10, TimeUnit.SECONDS);
        assertThatThrownBy(() -> delegate.authorizeStandingOrder(ua.obs.payment.api.v1.AuthorizeStandingOrderRequest.getDefaultInstance()))
                .isInstanceOfSatisfying(StatusRuntimeException.class, e -> assertThat(e.getStatus().getCode()).isEqualTo(Status.Code.PERMISSION_DENIED));

        var order = active(actor, "rent", 3);
        runner.run(); runner.run();
        var run = orders.payments(actor, order.id(), 0, 10);
        assertThat(run).hasSize(1); assertThat(run.getFirst().paymentState()).isEqualTo(PaymentState.QUEUED);
        var payment = paymentReads.get(actor, run.getFirst().paymentId());
        assertThat(payment.data().documentNumber()).isEqualTo("RENT-1"); assertThat(payment.data().documentDate()).isEqualTo(today()); assertThat(payment.authorizationReference()).isEqualTo("signed-rent");
        verify(screening).requireClear(CLIENT, payment.id(), payment.data());
        verify(risk).assess(argThat(s -> s.userId().equals(USER) && s.paymentId().equals(payment.id())));
        assertThat(orders.get(actor, order.id()).nextNumber()).isEqualTo(2);
        var mandate = orders.mandate(payment.id());
        assertThat(mandate.data().payment(mandate.number(), today())).isEqualTo(payment.data());
        assertThat(orders.mandate(payments.create(actor, "plain", valid("PLAIN")).id())).isNull();
        // The day of the next payment has come, although the service was down on it.
        sql.update("update payment.standing_orders set next_date=current_date - 1 where order_id=?", order.id());
        runner.run();
        assertThat(orders.payments(actor, order.id(), 0, 10)).extracting(StandingOrderRun::number).containsExactly(2, 1);
        sql.update("update payment.standing_orders set next_date=current_date - 1 where order_id=?", order.id());
        runner.run();
        assertThat(orders.get(actor, order.id()).state()).isEqualTo(StandingOrderState.COMPLETED);
        runner.run();
        assertThat(orders.payments(actor, order.id(), 0, 10)).hasSize(3);
    }

    @Test
    void outagesWaitClosedAccountsStopTheOrderAndAStoppedOrderSendsNothing() throws Exception {
        var actor = access.authenticate("valid", "rest");
        var order = active(actor, "waiting", 3);
        when(risk.assess(any())).thenThrow(new PaymentProblem(503, "SECURITY_REVIEW_UNAVAILABLE"));
        runner.run();
        var waiting = orders.payments(actor, order.id(), 0, 10).getFirst();
        assertThat(waiting.paymentState()).isEqualTo(PaymentState.AUTHORIZED); assertThat(waiting.waitingFor()).isEqualTo("SECURITY_REVIEW_UNAVAILABLE");
        // Pausing also takes back the payment that has not left yet.
        var current = orders.get(actor, order.id()); var paused = orders.pause(actor, order.id(), current.revision());
        reset(risk); when(risk.assess(any())).thenReturn(risk("CLEARED"));
        sql.update("update payment.standing_order_runs set next_attempt_at=now() - interval '1 second'");
        runner.run();
        assertThat(paymentReads.get(actor, waiting.paymentId()).state()).isEqualTo(PaymentState.CANCELLED);
        verify(risk, never()).assess(any());
        var resumed = orders.activate(actor, order.id(), paused.revision());
        assertThat(resumed.nextNumber()).isEqualTo(2);

        var closing = active(actor, "closing", 3);
        destinationStatus = AccountStatus.ACCOUNT_STATUS_CLOSED;
        runner.run();
        var stopped = orders.get(actor, closing.id());
        assertThat(stopped.state()).isEqualTo(StandingOrderState.PAUSED); assertThat(stopped.pauseReason()).isEqualTo("STANDING_ORDER_ACCOUNT_DENIED");
        assertThat(orders.payments(actor, closing.id(), 0, 10).getFirst().paymentState()).isEqualTo(PaymentState.FAILED);
        assertThat(sql.queryForObject("select count(*) from payment.dispatch_outbox", Long.class)).isZero();
        assertThat(orders.cancel(actor, closing.id(), stopped.revision()).state()).isEqualTo(StandingOrderState.CANCELLED);
    }

    @Autowired PaymentBatchCommands batchCommands;
    @Autowired PaymentBatches batches;
    @Test
    void batchCommandsRunInPortionsKeepPaymentsIndependentAndSurviveOutages() throws Exception {
        var actor = access.authenticate("valid", "rest");
        var imported = json.readValue(upload("type=DOMESTIC&name=Portions", "portions", csv(60)).body(), PaymentImport.class);
        payments.cancel(actor, "one-cancelled", imported.rows().get(1).paymentId(), 1);
        sourceAllowed = false;
        var refused = batchCommands.run(actor, imported.batchId(), BatchCommand.READY, 0);
        assertThat(refused.items()).filteredOn(item -> item.outcome() == BatchStep.Outcome.FAILED).hasSize(49).allSatisfy(item -> assertThat(item.issues()).isNotEmpty());
        sourceAllowed = true;
        var first = json.readValue(request("POST", "/api/v1/payments/batches/" + imported.batchId() + "/ready", "valid", null, null).body(), BatchStep.class);
        assertThat(first.items()).hasSize(50); assertThat(first.nextAfterPosition()).isEqualTo(50);
        assertThat(first.items().get(1).outcome()).isEqualTo(BatchStep.Outcome.SKIPPED); assertThat(first.items().get(1).state()).isEqualTo(PaymentState.CANCELLED);
        assertThat(batchCommands.run(actor, imported.batchId(), BatchCommand.READY, 0).items()).allMatch(item -> item.outcome() == BatchStep.Outcome.SKIPPED);
        var last = batchCommands.run(actor, imported.batchId(), BatchCommand.READY, 50);
        assertThat(last.items()).hasSize(10); assertThat(last.nextAfterPosition()).isNull();
        for (var item : batches.payments(actor, imported.batchId(), 0, 3).payments()) if (item.state() == PaymentState.READY)
            payments.authorize(CLIENT, item.id(), item.revision(), item.contentHash(), "batch-signature", "authorize-" + item.id(), AUTHORIZER);
        when(risk.assess(any())).thenReturn(risk("CLEARED")).thenThrow(new PaymentProblem(503, "SECURITY_REVIEW_UNAVAILABLE"));
        var interrupted = batchCommands.run(actor, imported.batchId(), BatchCommand.SUBMIT, 0);
        assertThat(interrupted.interruptedBy()).isEqualTo("SECURITY_REVIEW_UNAVAILABLE"); assertThat(interrupted.nextAfterPosition()).isEqualTo(2);
        reset(risk); when(risk.assess(any())).thenReturn(risk("CLEARED"));
        assertThat(batchCommands.run(actor, imported.batchId(), BatchCommand.SUBMIT, 2).items().getFirst().state()).isEqualTo(PaymentState.QUEUED);
        assertThat(sql.queryForObject("select count(*) from payment.dispatch_outbox", Long.class)).isEqualTo(2);
    }

    @Test
    void manualBatchTakesOwnUnsentPaymentsOnlyOnce() throws Exception {
        var actor = access.authenticate("valid", "rest");
        var one = payments.create(actor, "m1", valid("M1")); var two = payments.create(actor, "m2", valid("M2"));
        var body = Map.of("name", "Разом", "paymentIds", List.of(two.id(), one.id()));
        var created = request("POST", "/api/v1/payments/batches", "valid", "manual", body);
        assertThat(created.statusCode()).as(created.body()).isEqualTo(201);
        assertThat(request("POST", "/api/v1/payments/batches", "valid", "manual", body).body()).isEqualTo(created.body());
        assertThat(request("POST", "/api/v1/payments/batches", "valid", "manual-2", body).body()).contains("PAYMENT_ALREADY_IN_BATCH");
        assertThat(request("POST", "/api/v1/payments/batches", "other", "manual", body).statusCode()).isEqualTo(404);
        var id = json.readValue(created.body(), PaymentBatch.class).id();
        assertThat(batches.payments(actor, id, 0, 10).payments()).extracting(PaymentSnapshot::id).containsExactly(two.id(), one.id());
        assertThat(batches.list(actor, 0, 10).items()).hasSize(1);
        assertThat(request("POST", "/api/v1/payments/batches/" + id + "/approve", "valid", null, null).statusCode()).isIn(404, 405);
    }

    @Test
    void waitingPaymentsAreCountedInEveryCompanyOfThePerson() throws Exception {
        var actor = access.authenticate("valid", "rest"); var other = access.authenticate("other", "rest");
        payments.create(actor, "w-draft", valid("W1"));
        var ready = payments.create(actor, "w-ready", valid("W2")); payments.ready(actor, "w-ready-2", ready.id(), ready.revision());
        destinationClient = OTHER_CLIENT.toString();
        for (String number : List.of("W3", "W4")) { var draft = payments.create(other, number, valid(number)); payments.ready(other, number + "r", draft.id(), draft.revision()); }
        var response = request("GET", "/api/v1/payments/companies", "valid", null, null);
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        assertThat(json.readValue(response.body(), CompanyPayments[].class)).containsExactly(new CompanyPayments(CLIENT, "Перша", 1, 0, 0), new CompanyPayments(OTHER_CLIENT, "Друга", 2, 0, 0));
        permission = false;
        assertThat(request("GET", "/api/v1/payments/companies", "valid", null, null).body()).isEqualTo("[]");
        dependencyUnavailable = true;
        assertThat(request("GET", "/api/v1/payments/companies", "valid", null, null).statusCode()).isEqualTo(503);
    }

    @Test
    void budgetSeesSignedPaymentsUntilTheBankPostsThem() throws Exception {
        var actor = access.authenticate("valid", "rest"); payments.create(actor, "b-draft", valid("B0"));
        execute(actor, "B2"); var waiting = queued(actor, "B1");
        var executed = sql.queryForObject("select payment_id from payment.payments where state='EXECUTED'", UUID.class);
        var budget = ua.obs.payment.api.v1.PaymentBudgetServiceGrpc.newBlockingStub(stub(pki.leaf("budget", "spiffe://obs.test/budget")).getChannel()).withDeadlineAfter(10, TimeUnit.SECONDS);
        var request = ua.obs.payment.api.v1.ListBudgetPaymentsRequest.newBuilder().setClientId(CLIENT.toString());
        assertThat(budget.listBudgetPayments(request.build()).getPaymentsList()).extracting(ua.obs.payment.api.v1.BudgetPayment::getPaymentId).containsExactlyInAnyOrder(waiting.id().toString(), executed.toString());
        sql.update("insert into payment.account_operations(client_id,account_id,bank_operation_id,direction,amount_minor,currency,occurred_at,payment_id,fingerprint,recorded_at,recorded_by) values(?,?,'P','OUTGOING',1,'UAH',now(),?,repeat('0',64),now(),'test')", CLIENT, SOURCE, executed);
        var left = budget.listBudgetPayments(request.build()).getPaymentsList();
        assertThat(left).singleElement().satisfies(payment -> { assertThat(payment.getAmountMinor()).isPositive(); assertThat(payment.getCounterpartyIban()).startsWith("UA"); });
        assertThat(budget.listBudgetPayments(request.clone().addPaymentIds(executed.toString()).build()).getPaymentsCount()).isEqualTo(1);
        assertThat(budget.listBudgetPayments(request.clone().setClientId(OTHER_CLIENT.toString()).addPaymentIds(executed.toString()).build()).getPaymentsCount()).isZero();
        var stranger = ua.obs.payment.api.v1.PaymentBudgetServiceGrpc.newBlockingStub(stub(clientCertificate).getChannel()).withDeadlineAfter(10, TimeUnit.SECONDS);
        assertThatThrownBy(() -> stranger.listBudgetPayments(request.build())).satisfies(failure -> assertThat(Status.fromThrowable(failure).getCode()).isEqualTo(Status.Code.PERMISSION_DENIED));
    }

    @Autowired Contractors contractors;
    @Autowired Payouts payouts;
    private static final String[] TAX_IDS = java.util.stream.IntStream.iterate(300000000, i -> i + 1).mapToObj(ContractorDetailsTest::taxId).limit(4).toArray(String[]::new);
    private static ContractorDetails contractor(int i) {
        return new ContractorDetails("ФОП Петренко " + i, TAX_IDS[i], ContractorDetailsTest.iban(i), "Банк", "D-" + i, LocalDate.of(2026, 1, 15), "розробку ПЗ", 100_000L * (i + 1), null);
    }
    private static PayoutOrder payout(String prefix, PayoutOrder.Item... items) { return new PayoutOrder("ФОП " + prefix, SOURCE, today(), prefix, List.of(items)); }
    private static PayoutOrder.Item act(UUID contractor, String number) { return new PayoutOrder.Item(contractor, null, number, LocalDate.of(2026, 12, 1), null); }
    private HttpResponse<String> file(String path, String key, String csv) throws Exception {
        var builder = HttpRequest.newBuilder(URI.create("http://localhost:" + httpPort + "/api/v1/payments/" + path)).header("Authorization", "Bearer valid").header("Content-Type", "text/csv");
        if (key != null) builder.header("Idempotency-Key", key);
        return http.send(builder.POST(HttpRequest.BodyPublishers.ofString(csv)).build(), HttpResponse.BodyHandlers.ofString());
    }
    private void sign(PaymentActor actor, UUID batch) {
        batchCommands.run(actor, batch, BatchCommand.READY, 0);
        for (var item : batches.payments(actor, batch, 0, 50).payments()) payments.authorize(CLIENT, item.id(), item.revision(), item.contentHash(), "signature", "authorize-" + item.id(), AUTHORIZER);
    }

    @Test
    void everyPayoutGetsItsOwnSecurityDecisionAndOnlyReturnedOnesArePaidAgain() throws Exception {
        var actor = access.authenticate("valid", "rest"); var ids = new ArrayList<UUID>();
        for (int i = 0; i < 3; i++) ids.add(contractors.create(actor, contractor(i)).id());
        var order = payout("DEC", act(ids.get(0), "A1"), act(ids.get(1), "A1"), new PayoutOrder.Item(ids.get(2), 777L, "A1", LocalDate.of(2026, 12, 1), "Оплата за актом A1. Без ПДВ"));
        var preview = payouts.create(actor, null, order, true);
        assertThat(preview.batchId()).isNull(); assertThat(preview.newRecipients()).isEqualTo(3); assertThat(preview.totalMinor()).isEqualTo(300_777);
        var response = request("POST", "/api/v1/payments/payouts", "valid", "payout", order);
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        var created = json.readValue(response.body(), PayoutReport.class);
        assertThat(json.readValue(request("POST", "/api/v1/payments/payouts", "valid", "payout", order).body(), PayoutReport.class)).isEqualTo(created);
        var first = paymentReads.get(actor, created.rows().getFirst().paymentId());
        assertThat(first.data().purpose()).isEqualTo("Оплата за розробку ПЗ згідно з договором № D-0 від 15.01.2026, акт № A1 від 01.12.2026. Без ПДВ");
        assertThat(first.data().documentNumber()).isEqualTo("DEC-1"); assertThat(first.data().beneficiary().type()).isEqualTo("F");

        sign(actor, created.batchId());
        when(risk.assess(any())).thenReturn(risk("CLEARED"), risk("PENDING_REVIEW"), risk("REJECTED"));
        assertThat(batchCommands.run(actor, created.batchId(), BatchCommand.SUBMIT, 0).items()).extracting(BatchStep.Item::state)
                .containsExactly(PaymentState.QUEUED, PaymentState.UNDER_REVIEW, PaymentState.REJECTED);
        assertThat(sql.queryForObject("SELECT count(*) FROM payment.audit_outbox WHERE payload::jsonb->>'action'='PAYMENT_REVIEW_STARTED'", Long.class)).as("only the held payment").isEqualTo(1);
        verify(risk, times(3)).assess(any());
        var held = json.readValue(request("GET", "/api/v1/payments/payouts/" + created.batchId() + "/lines?state=UNDER_REVIEW", "valid", null, null).body(), PayoutLinePage.class);
        assertThat(held.lines()).singleElement().satisfies(line -> { assertThat(line.contractorName()).isEqualTo("ФОП Петренко 1"); assertThat(line.reissuable()).isFalse(); });
        var refused = payouts.lines(actor, created.batchId(), PaymentState.REJECTED, 0, 50).lines().getFirst();
        assertThat(refused.failureCode()).isEqualTo("SECURITY_REVIEW_DECLINED"); assertThat(refused.reissuable()).isTrue();

        // The first two acts are on their way; the third never left and may be paid again.
        var doubled = payouts.create(actor, "again", payout("DUP", act(ids.get(0), "A1"), act(ids.get(1), "A1"), act(ids.get(2), "A1")), false);
        assertThat(doubled.batchId()).isNull();
        assertThat(doubled.rows()).extracting(row -> row.issues().stream().map(ValidationIssue::code).toList()).containsExactly(List.of("ACT_ALREADY_PAID"), List.of("ACT_ALREADY_PAID"), List.of());
        assertThatThrownBy(() -> payouts.reissue(actor, "held", created.batchId(), payout("R0"), List.of(held.lines().getFirst().paymentId()))).hasMessage("INVALID_PAYMENT_STATE");
        var body = Map.of("name", "Повторно", "sourceAccountId", SOURCE, "documentDate", today(), "numberPrefix", "R1", "paymentIds", List.of(refused.paymentId()));
        var again = json.readValue(request("POST", "/api/v1/payments/payouts/" + created.batchId() + "/reissue", "valid", "reissue", body).body(), PayoutReport.class);
        assertThat(again.totalMinor()).isEqualTo(777); assertThat(again.batchId()).isNotNull();
        var replacement = payouts.lines(actor, again.batchId(), null, 0, 50).lines().getFirst();
        assertThat(replacement.state()).as("needs its own signature and decision").isEqualTo(PaymentState.DRAFT); assertThat(replacement.replaces()).isEqualTo(refused.paymentId());
        assertThat(payouts.lines(actor, created.batchId(), PaymentState.REJECTED, 0, 50).lines().getFirst()).satisfies(line -> { assertThat(line.replacedBy()).isEqualTo(replacement.paymentId()); assertThat(line.reissuable()).isFalse(); });
        assertThat(payouts.reissue(actor, "twice", created.batchId(), payout("R2"), List.of(refused.paymentId())).rows().getFirst().issues()).extracting(ValidationIssue::code).containsExactlyInAnyOrder("ACT_ALREADY_PAID", "ALREADY_REISSUED");

        dispatch.complete(dispatch.claim().orElseThrow(), new BankResult(true, "BANK-P", "ACCEPTED", false));
        payments.bankStatus(CLIENT, first.id(), "BANK-P", PaymentState.EXECUTED, "event-P", BANK, null);
        assertThat(payouts.get(actor, created.batchId()).newRecipients()).isEqualTo(2);
        assertThat(request("GET", "/api/v1/payments/payouts/" + created.batchId(), "other", null, null).statusCode()).isEqualTo(404);
        var manual = batches.create(actor, "plain", "Звичайний", List.of(payments.create(actor, "plain-payment", valid("PLAIN")).id()));
        assertThatThrownBy(() -> payouts.get(actor, manual.id())).hasMessage("PAYOUT_NOT_FOUND");
    }

    @Test
    void contractorsAndActsComeFromFilesAndOneWrongLineStopsTheWholeRegister() throws Exception {
        String head = "name;taxId;iban;bankName;contractNumber;contractDate;service;amount;vatRate\n";
        String good = "ФОП Перший;" + TAX_IDS[0] + ";" + ContractorDetailsTest.iban(0) + ";Банк;D-1;15.01.2026;дизайн;1000,00;\nФОП Другий;" + TAX_IDS[1] + ";" + ContractorDetailsTest.iban(1) + ";Банк;D-2;2026-01-15;оренду;1200;20\n";
        String bad = "ТОВ;12345678;UA00;Банк;D-3;15.01.2026;дизайн;;\n";
        assertThat(json.readValue(file("contractors/import?dryRun=true", null, head + good + bad).body(), ContractorImport.class).rows()).extracting(ContractorImport.Row::status)
                .containsExactly(ContractorImport.Status.VALID, ContractorImport.Status.VALID, ContractorImport.Status.INVALID);
        var actor = access.authenticate("valid", "rest"); assertThat(contractors.search(actor, null, 0, 50).contractors()).isEmpty();
        assertThat(json.readValue(file("contractors/import", null, head + good + bad).body(), ContractorImport.class).rows().get(2).issues()).extracting(ValidationIssue::code).contains("INVALID_TAX_ID", "INVALID_UA_IBAN");
        assertThat(json.readValue(file("contractors/import", null, head + good).body(), ContractorImport.class).rows()).allMatch(row -> row.status() == ContractorImport.Status.DUPLICATE);
        assertThat(contractors.search(actor, "другий", 0, 50).contractors()).hasSize(1);

        String query = "payouts/import?name=Acts&sourceAccountId=" + SOURCE + "&documentDate=" + today() + "&numberPrefix=CSV", acts = "taxId;actNumber;actDate;amount\n" + TAX_IDS[0] + ";7;01.12.2026;\n";
        var stopped = json.readValue(file(query, "acts", acts + TAX_IDS[1] + ";7;01.12.2026;1,234\n" + TAX_IDS[3] + ";7;01.12.2026;5\n").body(), PayoutReport.class);
        assertThat(stopped.batchId()).isNull();
        assertThat(stopped.rows()).extracting(row -> row.issues().stream().map(ValidationIssue::code).toList()).containsExactly(List.of(), List.of("INVALID_AMOUNT"), List.of("CONTRACTOR_NOT_FOUND"));
        assertThat(sql.queryForObject("select count(*) from payment.payments", Long.class)).isZero();
        var response = file(query, "acts", acts + TAX_IDS[1] + ";7;01.12.2026;\n");
        var created = json.readValue(response.body(), PayoutReport.class);
        assertThat(created.batchId()).as(response.body()).isNotNull();
        var taxed = paymentReads.get(actor, created.rows().get(1).paymentId()).data();
        assertThat(taxed.domestic().vatAmountMinor()).isEqualTo(20_000); assertThat(taxed.purpose()).endsWith("у т.ч. ПДВ 20% - 200,00 грн");
        assertThat(json.readValue(file(query.replace("CSV", "NEW"), "same", acts + TAX_IDS[0] + ";7;01.12.2026;\n").body(), PayoutReport.class).rows()).allMatch(row -> row.issues().getFirst().code().equals("ACT_ALREADY_PAID"));
        assertThat(file("payouts/import?name=A&sourceAccountId=" + SOURCE + "&documentDate=" + today() + "&numberPrefix=X", "c", "taxId;actNo\n1;2").body()).contains("COLUMN_REQUIRED", "UNKNOWN_COLUMN");
    }

    @Test
    void contractorChangesAreVisibleAndProtected() throws Exception {
        var actor = access.authenticate("valid", "rest"); var made = contractors.create(actor, contractor(0));
        assertThat(made.requisitesChangedAt()).isNull();
        assertThatThrownBy(() -> contractors.create(actor, contractor(0))).hasMessage("CONTRACTOR_ALREADY_EXISTS");
        var other = contractor(0); other = new ContractorDetails(other.name(), other.taxId(), ContractorDetailsTest.iban(9), other.bankName(), other.contractNumber(), other.contractDate(), other.service(), null, null);
        var changed = request("PUT", "/api/v1/payments/contractors/" + made.id(), "valid", null, Map.of("expectedRevision", made.revision(), "details", other));
        assertThat(changed.statusCode()).as(changed.body()).isEqualTo(200);
        var value = json.readValue(changed.body(), Contractor.class);
        assertThat(value.requisitesChangedBy()).isEqualTo(USER); assertThat(value.revision()).isGreaterThan(made.revision());
        assertThatThrownBy(() -> contractors.delete(actor, made.id(), made.revision())).hasMessage("REVISION_CONFLICT");
        assertThat(payouts.create(actor, "none", payout("N", act(made.id(), "1")), false).rows().getFirst().issues()).extracting(ValidationIssue::code).containsExactly("REQUIRED");
        assertThat(request("GET", "/api/v1/payments/contractors/" + made.id(), "other", null, null).statusCode()).isEqualTo(404);
        contractors.delete(actor, made.id(), value.revision());
        assertThat(payouts.create(actor, "gone", payout("N", act(made.id(), "1")), false).rows().getFirst().issues()).extracting(ValidationIssue::code).containsExactly("CONTRACTOR_NOT_FOUND");
        assertThat(sql.queryForList("SELECT operation FROM payment.contractor_history ORDER BY event_id", String.class)).containsExactly("CREATE", "UPDATE", "DELETE");
        assertThat(sql.queryForList("SELECT payload FROM payment.audit_outbox", String.class)).noneMatch(event -> event.contains(TAX_IDS[0]) || event.contains("Петренко"));
        permission = false;
        assertThat(request("GET", "/api/v1/payments/contractors", "valid", null, null).statusCode()).isEqualTo(403);
    }

    @Autowired BeneficiaryDirectory directory;
    private void execute(PaymentActor actor, String number) {
        var queued = queued(actor, number);
        dispatch.complete(dispatch.claim().orElseThrow(), new BankResult(true, "BANK-" + number, "ACCEPTED", false));
        payments.bankStatus(CLIENT, queued.id(), "BANK-" + number, PaymentState.EXECUTED, "event-" + number, BANK, null);
        payments.bankStatus(CLIENT, queued.id(), "BANK-" + number, PaymentState.EXECUTED, "event-" + number, BANK, null);
    }

    @Test
    void executedPaymentRemembersItsRecipientWithoutTouchingSavedRequisites() throws Exception {
        var actor = access.authenticate("valid", "rest");
        execute(actor, "FIRST");
        var remembered = directory.search(actor, null, PaymentType.DOMESTIC, 0, 10).items().getFirst();
        assertThat(remembered.source()).isEqualTo(BeneficiarySource.PAYMENT); assertThat(remembered.useCount()).isEqualTo(1);
        assertThat(remembered.details().beneficiary()).isEqualTo(valid("FIRST").beneficiary());
        var renamed = directory.replace(actor, remembered.id(), remembered.revision(), "Постачальник", remembered.details());
        assertThat(renamed.requisitesChangedAt()).isNull();
        execute(actor, "SECOND");
        var used = directory.get(actor, remembered.id());
        assertThat(used.useCount()).isEqualTo(2); assertThat(used.label()).isEqualTo("Постачальник"); assertThat(used.revision()).isEqualTo(renamed.revision());
        assertThat(sql.queryForObject("select count(*) from payment.beneficiaries", Long.class)).isEqualTo(1);
        // A deleted recipient comes back as a new entry when it is paid again.
        directory.delete(actor, used.id(), used.revision());
        execute(actor, "THIRD");
        assertThat(directory.search(actor, "", null, 0, 10).items()).hasSize(1).noneMatch(entry -> entry.id().equals(used.id()));
    }

    @Test
    void salariesAreNotRememberedAsRecipients() throws Exception {
        var actor = access.authenticate("valid", "rest");
        var draft = stub(payrollCertificate).createPayrollDraft(payrollRequest("SALARY-DIR"));
        var id = UUID.fromString(draft.getId());
        var ready = payments.ready(actor, "salary-ready", id, draft.getRevision());
        var authorized = payments.authorize(CLIENT, id, ready.revision(), ready.contentHash(), "salary-signature", "salary-auth", AUTHORIZER);
        payments.submit(actor, "salary-submit", id, authorized.revision());
        dispatch.complete(dispatch.claim().orElseThrow(), new BankResult(true, "BANK-SALARY", "ACCEPTED", false));
        payments.bankStatus(CLIENT, id, "BANK-SALARY", PaymentState.EXECUTED, "salary-event", BANK, null);
        assertThat(directory.search(actor, "", null, 0, 10).items()).isEmpty();
    }

    private PaymentSnapshot authorizedPayment(PaymentActor actor, String number) {
        var draft = payments.create(actor, number + "-create", valid(number));
        var ready = payments.ready(actor, number + "-ready", draft.id(), draft.revision());
        return payments.authorize(CLIENT, draft.id(), ready.revision(), ready.contentHash(), "signature-" + number, number + "-authorize", AUTHORIZER);
    }
    private PaymentSnapshot held(PaymentActor actor, String number) {
        when(risk.assess(any())).thenReturn(new ua.obs.payment.integration.antifraud.PaymentRisk.Assessment(UUID.randomUUID(),
                ua.obs.payment.integration.antifraud.PaymentRisk.Status.PENDING_REVIEW));
        var authorized = authorizedPayment(actor, number);
        var held = payments.submit(actor, number + "-submit", authorized.id(), authorized.revision());
        assertThat(held.state()).isEqualTo(PaymentState.UNDER_REVIEW);
        assertThat(dispatch.claim()).isEmpty();
        sql.update("update payment.risk_reviews set next_check_at=now()-interval '1 second' where payment_id=?", held.id());
        return held;
    }

    @Test
    void unavailableSanctionsPreventBothAssessmentAndQueueing() {
        var actor = access.authenticate("valid", "rest");
        var signed = authorizedPayment(actor, "SCREEN");
        doThrow(new PaymentProblem(503, "COMPLIANCE_UNAVAILABLE")).when(screening).requireClear(any(), any(), any());
        assertThatThrownBy(() -> payments.submit(actor, "blocked-submit", signed.id(), signed.revision()))
                .hasMessage("COMPLIANCE_UNAVAILABLE");
        assertThat(paymentReads.get(actor, signed.id())).isEqualTo(signed);
        assertThat(sql.queryForObject("select count(*) from payment.dispatch_outbox", Long.class)).isZero();
        verifyNoInteractions(risk, bank);
    }

    private ua.obs.payment.dispatch.PaymentDispatcher worker(PaymentAccess accountService) {
        return new ua.obs.payment.dispatch.PaymentDispatcher(dispatch, bank, dispatchOrders,
                screening, risk, accountService, dispatchCodec, Duration.ofMinutes(2), 10000, 1000);
    }

    private void makeDue() {
        sql.update("update payment.dispatch_outbox set available_at=now()-interval '1 second' where state='PENDING'");
    }

    @Test
    void migrationPreservesPriorReviewsAndRequiresLookupForEveryPossibleLegacySend() {
        sql.execute("CREATE DATABASE legacy_dispatch");
        var url = DATABASE.getJdbcUrl().replace("/" + DATABASE.getDatabaseName(), "/legacy_dispatch");
        var flyway = org.flywaydb.core.Flyway.configure().dataSource(url, DATABASE.getUsername(), DATABASE.getPassword())
                .schemas("payment").defaultSchema("payment");
        flyway.target("13").load().migrate();
        var legacy = new JdbcTemplate(new org.springframework.jdbc.datasource.DriverManagerDataSource(
                url, DATABASE.getUsername(), DATABASE.getPassword()));
        var fresh = UUID.randomUUID(); var manual = UUID.randomUUID(); var pending = UUID.randomUUID();
        var leased = UUID.randomUUID(); var exhausted = UUID.randomUUID();
        for (var id : List.of(fresh, manual, pending, leased, exhausted)) {
            legacy.update("""
                    insert into payment.payments (payment_id,client_id,created_by,instruction,state,content_hash,authorization_reference,created_at,updated_at)
                    values (?,?,?,'{}',?,repeat('a',64),'signed',now(),now())
                    """, id, CLIENT, USER, id.equals(leased) ? "SENDING" : id.equals(exhausted) ? "FAILED" : "QUEUED");
            legacy.update("insert into payment.dispatch_outbox (payment_id,state,available_at,created_at,updated_at) values (?,'PENDING',now(),now(),now())", id);
        }
        legacy.update("insert into payment.risk_reviews values (?,?,now(),now(),now())", fresh, ASSESSMENT);
        // A manual retry reset attempts before the migration. Only the history still identifies it.
        legacy.update("""
                insert into payment.payment_history (payment_id,client_id,from_state,to_state,revision,operation,caller,occurred_at)
                values (?,?,'FAILED','QUEUED',4,'RETRY','test',now())
                """, manual, CLIENT);
        legacy.update("update payment.dispatch_outbox set attempts=1 where payment_id=?", pending);
        legacy.update("update payment.dispatch_outbox set state='LEASED', lease_token=uuidv7(), lease_until=now() where payment_id=?", leased);
        legacy.update("update payment.dispatch_outbox set state='DONE', retry_allowed=true where payment_id=?", exhausted);
        flyway.target("14").load().migrate();
        assertThat(legacy.queryForList("select payment_id from payment.dispatch_outbox where reconciliation_required", UUID.class))
                .containsExactlyInAnyOrder(manual, pending, leased, exhausted);
        assertThat(legacy.queryForList("select payment_id from payment.dispatch_outbox where assessment_id=?", UUID.class, ASSESSMENT))
                .containsExactly(fresh);

        var definite = UUID.randomUUID();
        legacy.update("update payment.payments set failure_code='DISPATCH_ATTEMPTS_EXHAUSTED' where payment_id=?", exhausted);
        legacy.update("""
                insert into payment.payments (payment_id,client_id,created_by,instruction,state,failure_code,content_hash,authorization_reference,created_at,updated_at)
                values (?,?,?,'{}','FAILED','BANK_REJECTED',repeat('a',64),'signed',now(),now())
                """, definite, CLIENT, USER);
        legacy.update("insert into payment.dispatch_outbox (payment_id,state,available_at,created_at,updated_at) values (?,'DONE',now(),now(),now())", definite);
        flyway.target("latest").load().migrate();
        assertThat(legacy.queryForList("select payment_id from payment.payments where state='OUTCOME_UNKNOWN'", UUID.class)).containsExactly(exhausted);
        assertThat(legacy.queryForObject("select state from payment.dispatch_outbox where payment_id=?", String.class, exhausted)).isEqualTo("PENDING");
        assertThat(legacy.queryForObject("select state from payment.payments where payment_id=?", String.class, definite)).isEqualTo("FAILED");
        assertThat(legacy.queryForObject("select operation from payment.payment_history where payment_id=?", String.class, exhausted)).isEqualTo("DISPATCH_UNKNOWN");
    }

    @Test
    void preflightOutagesNeverSubmitOrSpendBankAttemptsAndLiveRiskCanVeto() {
        var actor = access.authenticate("valid", "rest");
        var payment = queued(actor, "DEFER");
        var accountService = mock(PaymentAccess.class);
        var worker = worker(accountService);
        var prepared = mock(BankGateway.Prepared.class);
        when(bank.prepare(any(), isNull())).thenReturn(prepared);
        doThrow(new PaymentProblem(503, "COMPLIANCE_UNAVAILABLE"), new PaymentProblem(409, "PAYMENT_UNDER_REVIEW"))
                .doNothing().when(screening).requireClear(any(), any(), any());
        when(risk.permitsDispatch(any(), eq(ASSESSMENT))).thenThrow(new PaymentProblem(503, "SECURITY_REVIEW_UNAVAILABLE"))
                .thenReturn(false);
        for (int i = 0; i < 3; i++) {
            makeDue();
            worker.dispatch();
            assertThat(paymentReads.get(actor, payment.id()).state()).isEqualTo(PaymentState.QUEUED);
            assertThat(sql.queryForObject("select attempts from payment.dispatch_outbox", Integer.class)).isZero();
            assertThat(sql.queryForObject("select reconciliation_required from payment.dispatch_outbox", Boolean.class)).isFalse();
        }
        makeDue();
        worker.dispatch();
        assertThat(paymentReads.get(actor, payment.id()).failureCode()).isEqualTo("SECURITY_REVIEW_DECLINED");
        verify(risk, times(2)).permitsDispatch(any(), eq(ASSESSMENT));
        verify(accountService, times(4)).requireActiveAccount(CLIENT, payment.data().sourceAccountId(), payment.data().currency());
        verify(bank, never()).lookup(any());
        verifyNoInteractions(prepared);
        assertThat(sql.queryForObject("select count(*) from payment.payment_history where operation='DISPATCH_DEFERRED'", Long.class)).isEqualTo(3);
    }

    @Test
    void accountBlockAndChangedInstructionCannotReachTheBank() {
        var actor = access.authenticate("valid", "rest");
        var payment = queued(actor, "HOLD");
        var accounts = mock(PaymentAccess.class);
        doThrow(new PaymentProblem(403, "ACCOUNT_DENIED")).when(accounts).requireActiveAccount(any(), any(), any());
        var worker = worker(accounts);
        worker.dispatch();
        assertThat(paymentReads.get(actor, payment.id()).state()).isEqualTo(PaymentState.QUEUED);
        assertThat(sql.queryForObject("select last_code from payment.dispatch_outbox", String.class)).isEqualTo("DISPATCH_ACCOUNT_BLOCKED");
        assertThat(sql.queryForObject("select attempts from payment.dispatch_outbox", Integer.class)).isZero();
        sql.update("update payment.payments set instruction=jsonb_set(instruction, '{amountMinor}', '9999999') where payment_id=?", payment.id());
        makeDue();
        worker.dispatch();
        assertThat(paymentReads.get(actor, payment.id()).failureCode()).isEqualTo("CONTENT_HASH_MISMATCH");
        verify(accounts).requireActiveAccount(CLIENT, payment.data().sourceAccountId(), payment.data().currency());
        verifyNoInteractions(bank);
    }

    @Test
    void lostAcceptanceIsReadOnlyEvenWhenAuthorizationHasSinceChanged() {
        var actor = access.authenticate("valid", "rest");
        var payment = queued(actor, "AMBIGUOUS");
        var worker = worker(mock(PaymentAccess.class));
        var prepared = mock(BankGateway.Prepared.class);
        when(bank.prepare(any(), isNull())).thenReturn(prepared);
        when(risk.permitsDispatch(any(), eq(ASSESSMENT))).thenReturn(true);
        when(prepared.submit()).thenAnswer(call -> {
            assertThat(sql.queryForObject("select reconciliation_required from payment.dispatch_outbox", Boolean.class)).isTrue();
            throw new IllegalStateException("outcome unknown");
        });
        worker.dispatch();
        assertThat(paymentReads.get(actor, payment.id()).state()).isEqualTo(PaymentState.QUEUED);
        doThrow(new PaymentProblem(409, "PAYMENT_UNDER_REVIEW")).when(screening).requireClear(any(), any(), any());
        when(bank.lookup(any())).thenReturn(BankLookup.Status.UNKNOWN, new BankLookup.Accepted("BANK-SAME", null));
        makeDue(); worker.dispatch();
        assertThat(paymentReads.get(actor, payment.id()).state()).isEqualTo(PaymentState.QUEUED);
        makeDue(); worker.dispatch();
        var result = paymentReads.get(actor, payment.id());
        assertThat(result.state()).isEqualTo(PaymentState.IN_BANK);
        assertThat(result.bankPaymentId()).isEqualTo("BANK-SAME");
        verify(prepared).submit();
        verify(bank, times(2)).lookup(argThat(value -> value.id().equals(payment.id()) && value.contentHash().equals(payment.contentHash())));
        verify(risk).permitsDispatch(any(), eq(ASSESSMENT));
    }

    @Test
    void expiredLeaseBeforeSendingIsFencedAndAfterSendingRequiresProofAndNewChecks() {
        var actor = access.authenticate("valid", "rest");
        var payment = queued(actor, "LEASE-FENCE");
        var old = dispatch.claim().orElseThrow();
        sql.update("update payment.dispatch_outbox set lease_until = now() - interval '1 second'");
        assertThat(dispatch.startSubmission(old)).isEmpty();
        var current = dispatch.claim().orElseThrow();
        var sent = dispatch.startSubmission(current).orElseThrow();
        assertThat(dispatch.startSubmission(current)).isEmpty();
        assertThat(sent.leaseToken()).isNotEqualTo(current.leaseToken());
        sql.update("update payment.dispatch_outbox set lease_until = now() - interval '1 second'");
        var worker = worker(mock(PaymentAccess.class));
        when(bank.lookup(any())).thenReturn(BankLookup.Status.NOT_ACCEPTED);
        var prepared = mock(BankGateway.Prepared.class);
        when(bank.prepare(any(), isNull())).thenReturn(prepared);
        when(prepared.submit()).thenReturn(new BankResult(true, "BANK-NEW", "BANK_ACCEPTED", false));
        when(risk.permitsDispatch(any(), eq(ASSESSMENT))).thenReturn(true);
        clearInvocations(screening);
        worker.dispatch();
        var order = inOrder(bank, screening, risk, prepared);
        order.verify(bank).lookup(any());
        order.verify(screening).requireClear(eq(CLIENT), eq(payment.id()), any());
        order.verify(risk).permitsDispatch(any(), eq(ASSESSMENT));
        order.verify(prepared).submit();
        assertThat(paymentReads.get(actor, payment.id()).bankPaymentId()).isEqualTo("BANK-NEW");
        assertThat(dispatch.complete(sent, new BankResult(true, "STALE", null, false))).isFalse();
    }

    @Test
    void withoutAFraudDecisionThePaymentStaysAuthorizedAndADeclinedOneNeverReachesTheBank() {
        var actor = access.authenticate("valid", "rest");
        var authorized = authorizedPayment(actor, "RISK");
        when(risk.assess(any())).thenThrow(new PaymentProblem(503, "SECURITY_REVIEW_UNAVAILABLE"));
        assertThatThrownBy(() -> payments.submit(actor, "risk-down", authorized.id(), authorized.revision())).hasMessage("SECURITY_REVIEW_UNAVAILABLE");
        assertThat(paymentReads.get(actor, authorized.id())).isEqualTo(authorized);
        reset(risk); when(risk.assess(any())).thenReturn(risk("REJECTED"));
        var declined = payments.submit(actor, "risk-denied", authorized.id(), authorized.revision());
        assertThat(declined.state()).isEqualTo(PaymentState.REJECTED);
        assertThat(declined.failureCode()).isEqualTo("SECURITY_REVIEW_DECLINED");
        assertThat(sql.queryForObject("select count(*) from payment.dispatch_outbox", Long.class)).isZero();
        verify(risk).assess(argThat(s -> s.userId().equals(USER) && s.revision() == authorized.revision() && s.contentHash().equals(authorized.contentHash())));
        assertThatThrownBy(() -> payments.retry(actor, "risk-retry", declined.id(), declined.revision())).hasMessage("PAYMENT_NOT_RETRYABLE");
    }

    @Test
    void heldPaymentIsQueuedOnlyAfterReleaseAndACleanSanctionsCheck() {
        var actor = access.authenticate("valid", "rest");
        var held = held(actor, "HELD");
        when(risk.current(any(), any())).thenReturn(risk("PENDING_REVIEW"));
        reviewer.review();
        assertThat(paymentReads.get(actor, held.id()).revision()).isEqualTo(held.revision());
        when(risk.current(any(), any())).thenReturn(risk("RELEASED"));
        doThrow(new PaymentProblem(409, "PAYMENT_UNDER_REVIEW")).when(screening).requireClear(any(), any(), any());
        sql.update("update payment.risk_reviews set next_check_at=now()-interval '1 second'");
        reviewer.review();
        assertThat(paymentReads.get(actor, held.id()).state()).isEqualTo(PaymentState.UNDER_REVIEW);
        doNothing().when(screening).requireClear(any(), any(), any());
        sql.update("update payment.risk_reviews set next_check_at=now()-interval '1 second'");
        reviewer.review();
        assertThat(paymentReads.get(actor, held.id()).state()).isEqualTo(PaymentState.QUEUED);
        assertThat(dispatch.claim().orElseThrow().payment().id()).isEqualTo(held.id());
        reviewer.review();
        verify(risk, times(3)).current(eq(held.id()), any());
        assertThat(paymentReads.history(actor, held.id(), 0, 20)).extracting(PaymentHistory::operation).contains("REVIEW_RELEASED");
    }

    @Test
    void rejectedExpiredAndCancelledReviewsAreFinal() {
        var actor = access.authenticate("valid", "rest");
        for (var outcome : Map.of("REJECTED", "SECURITY_REVIEW_DECLINED", "EXPIRED", "SECURITY_REVIEW_EXPIRED").entrySet()) {
            var held = held(actor, "FINAL-" + outcome.getKey());
            when(risk.current(any(), any())).thenReturn(risk(outcome.getKey()));
            reviewer.review();
            var result = paymentReads.get(actor, held.id());
            assertThat(result.state()).isEqualTo(PaymentState.REJECTED); assertThat(result.failureCode()).isEqualTo(outcome.getValue());
        }
        var held = held(actor, "CANCELLED");
        payments.cancel(actor, "review-cancel", held.id(), held.revision());
        when(risk.current(any(), any())).thenReturn(risk("RELEASED"));
        reviewer.review();
        assertThat(paymentReads.get(actor, held.id()).state()).isEqualTo(PaymentState.CANCELLED);
        assertThat(dispatch.claim()).isEmpty();
    }

    @Test
    void unknownOutcomeRecoveryReusesOutboxAndPermanentRejectionCannotBeRetried() {
        var actor = access.authenticate("valid", "rest");
        var original = queued(actor, "RECOVERY");
        var claim = dispatch.claim().orElseThrow();
        sql.update("update payment.dispatch_outbox set attempts=8 where payment_id=?", original.id());
        assertThat(dispatch.complete(claim, BankResult.retry("BANK_CONNECTOR_UNAVAILABLE"))).isTrue();
        var failed = paymentReads.get(actor, original.id());
        assertThat(failed.state()).isEqualTo(PaymentState.OUTCOME_UNKNOWN);
        sourceAllowed = false;
        assertThatThrownBy(() -> payments.retry(actor, "recovery-denied", original.id(), failed.revision())).isInstanceOf(PaymentProblem.class);
        sourceAllowed = true;
        var retried = payments.retry(actor, "recovery-manual", original.id(), failed.revision());
        assertThat(retried.id()).isEqualTo(original.id());
        assertThat(retried.contentHash()).isEqualTo(original.contentHash());
        assertThat(retried.authorizationReference()).isEqualTo(original.authorizationReference());
        assertThat(sql.queryForObject("select count(*) from payment.dispatch_outbox where payment_id=?", Long.class, original.id())).isEqualTo(1);
        assertThat(sql.queryForObject("select assessment_id from payment.dispatch_outbox", UUID.class)).isEqualTo(ASSESSMENT);
        when(bank.lookup(any())).thenReturn(BankLookup.Status.UNKNOWN, new BankLookup.Accepted("RECOVERED-ACCEPTANCE", null));
        var worker = worker(mock(PaymentAccess.class));
        worker.dispatch();
        assertThat(paymentReads.get(actor, original.id()).state()).isEqualTo(PaymentState.QUEUED);
        makeDue();
        worker.dispatch();
        assertThat(paymentReads.get(actor, original.id()).bankPaymentId()).isEqualTo("RECOVERED-ACCEPTANCE");
        verify(bank, times(2)).lookup(argThat(snapshot -> snapshot.id().equals(original.id())));
        verify(bank, never()).prepare(any(), any());
        verify(risk, never()).permitsDispatch(any(), any());
        var rejected = queued(actor, "PERMANENT");
        dispatch.complete(dispatch.claim().orElseThrow(), new BankResult(false, null, "BANK_REJECTED", false));
        var permanent = paymentReads.get(actor, rejected.id());
        assertThat(permanent.state()).isEqualTo(PaymentState.FAILED);
        assertThatThrownBy(() -> payments.retry(actor, "permanent-retry", rejected.id(), permanent.revision()))
                .isInstanceOfSatisfying(PaymentProblem.class, e -> assertThat(e.code()).isEqualTo("PAYMENT_NOT_RETRYABLE"));
    }

    /** Sends the payment, loses the answer and uses up every attempt. */
    private PaymentSnapshot outcomeUnknown(PaymentActor actor, String name) {
        var original = queued(actor, name);
        var live = dispatch.startSubmission(dispatch.claim().orElseThrow()).orElseThrow();
        sql.update("update payment.dispatch_outbox set attempts=8 where payment_id=?", original.id());
        assertThat(dispatch.complete(live, BankResult.retry("BANK_CONNECTOR_UNAVAILABLE"))).isTrue();
        var unknown = paymentReads.get(actor, original.id());
        assertThat(unknown.state()).isEqualTo(PaymentState.OUTCOME_UNKNOWN);
        assertThat(unknown.failureCode()).isNull();
        return unknown;
    }

    @Test
    void lostAnswersAreLookedUpUntilTheBankDecidesAndNeverResent() {
        var actor = access.authenticate("valid", "rest");
        var worker = worker(mock(PaymentAccess.class));
        var unknown = outcomeUnknown(actor, "LOST");
        assertThat(dispatch.claim()).as("waits before the next lookup").isEmpty();
        assertThatThrownBy(() -> payments.cancel(actor, "lost-cancel", unknown.id(), unknown.revision())).hasMessage("INVALID_PAYMENT_STATE");
        when(bank.lookup(any())).thenReturn(BankLookup.Status.UNKNOWN);
        for (int i = 0; i < 12; i++) { makeDue(); worker.dispatch(); }
        assertThat(paymentReads.get(actor, unknown.id())).as("lookups change nothing the customer sees").isEqualTo(unknown);
        when(bank.lookup(any())).thenReturn(new BankLookup.Accepted("LATE-ID", null));
        makeDue(); worker.dispatch();
        assertThat(paymentReads.get(actor, unknown.id()).state()).isEqualTo(PaymentState.IN_BANK);
        assertThat(paymentReads.get(actor, unknown.id()).bankPaymentId()).isEqualTo("LATE-ID");

        var refused = outcomeUnknown(actor, "NEVER-TAKEN");
        when(bank.lookup(any())).thenReturn(BankLookup.Status.NOT_ACCEPTED);
        makeDue(); worker.dispatch();
        var failed = paymentReads.get(actor, refused.id());
        assertThat(failed.state()).isEqualTo(PaymentState.FAILED);
        assertThat(failed.failureCode()).isEqualTo("DISPATCH_ATTEMPTS_EXHAUSTED");
        makeDue(); worker.dispatch();
        verify(bank, never()).prepare(any(), any());
        assertThat(payments.retry(actor, "sure-now", refused.id(), failed.revision()).state()).isEqualTo(PaymentState.QUEUED);
    }

    @Test
    void crashAfterTheLastSubmissionAlsoLeavesTheOutcomeUnknown() {
        var actor = access.authenticate("valid", "rest");
        var payment = queued(actor, "CRASH");
        dispatch.startSubmission(dispatch.claim().orElseThrow()).orElseThrow();
        sql.update("update payment.dispatch_outbox set attempts=8, lease_until=now()-interval '1 second'");
        assertThat(dispatch.claim()).isEmpty();
        assertThat(paymentReads.get(actor, payment.id()).state()).isEqualTo(PaymentState.OUTCOME_UNKNOWN);
        assertThat(dispatch.claim()).as("then it is looked up").isPresent();
    }

    @Test
    void lateBankReportIsAcceptedOnlyForTheExactPaymentThatWasSent() {
        var actor = access.authenticate("valid", "rest");
        var unknown = outcomeUnknown(actor, "LATE");
        assertThatThrownBy(() -> payments.bankStatus(CLIENT, unknown.id(), "BANK-LATE", PaymentState.EXECUTED, "late", BANK, null)).hasMessage("BANK_PAYMENT_ID_MISMATCH");
        assertThatThrownBy(() -> payments.bankStatus(CLIENT, unknown.id(), "BANK-LATE", PaymentState.EXECUTED, "late", BANK, "b".repeat(64))).hasMessage("CONTENT_HASH_MISMATCH");
        assertThatThrownBy(() -> payments.bankStatus(OTHER_CLIENT, unknown.id(), "BANK-LATE", PaymentState.EXECUTED, "late", BANK, unknown.contentHash())).hasMessage("PAYMENT_NOT_FOUND");
        var executed = payments.bankStatus(CLIENT, unknown.id(), "BANK-LATE", PaymentState.EXECUTED, "late", BANK, unknown.contentHash());
        assertThat(executed.state()).isEqualTo(PaymentState.EXECUTED);
        assertThat(payments.bankStatus(CLIENT, unknown.id(), "BANK-LATE", PaymentState.EXECUTED, "late", BANK, unknown.contentHash())).isEqualTo(executed);
        assertThat(paymentReads.history(actor, unknown.id(), 0, 20)).extracting(PaymentHistory::operation).contains("DISPATCH_UNKNOWN", "BANK_ACCEPTANCE", "BANK_STATUS");
        makeDue();
        assertThat(dispatch.claim()).as("nothing is sent or looked up again").isEmpty();

        // The report overtakes the reply: the worker's own late answer must not undo it.
        var racing = queued(actor, "RACE");
        var live = dispatch.startSubmission(dispatch.claim().orElseThrow()).orElseThrow();
        assertThat(payments.bankStatus(CLIENT, racing.id(), "BANK-RACE", PaymentState.EXECUTED, "race", BANK, racing.contentHash()).state()).isEqualTo(PaymentState.EXECUTED);
        assertThat(dispatch.complete(live, BankResult.retry("BANK_CONNECTOR_UNAVAILABLE"))).isFalse();

        var unsent = queued(actor, "UNSENT");
        assertThatThrownBy(() -> payments.bankStatus(CLIENT, unsent.id(), "BANK-UNSENT", PaymentState.EXECUTED, "unsent", BANK, unsent.contentHash()))
                .as("the bank cannot know a payment that was never sent").hasMessage("BANK_PAYMENT_ID_MISMATCH");
    }

    @Test
    void competingWorkersClaimOneLeaseAndNumericCurrencyChecksUseAlphaCode() throws Exception {
        var actor = access.authenticate("valid", "rest");
        var normal = valid("NUMERIC");
        var numeric = new PaymentData(normal.type(), normal.sourceAccountId(), null, normal.documentNumber(), normal.documentDate(),
                normal.valueDate(), normal.amountMinor(), "980", normal.purpose(), normal.beneficiary(), List.of(), null, null, null);
        var created = payments.create(actor, "numeric", numeric);
        assertThat(created.data().currency()).isEqualTo("UAH");
        assertThat(payments.create(actor, "numeric", numeric).id()).as("the same request again").isEqualTo(created.id());
        assertThat(payments.replace(actor, "numeric-replace", created.id(), created.revision(), numeric).data().currency()).isEqualTo("UAH");
        created = paymentReads.get(actor, created.id());
        assertThat(paymentReads.validate(actor, created.id(), created.revision()).valid()).isTrue();
        assertThat(checkedCurrency).isEqualTo("UAH");
        var original = queued(actor, "WORKERS");
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var results = workers.invokeAll(List.<Callable<Optional<DispatchClaim>>>of(dispatch::claim, dispatch::claim));
            var claimed = results.stream().map(r -> { try { return r.get(); } catch (Exception e) { throw new RuntimeException(e); } }).toList();
            assertThat(claimed.stream().filter(Optional::isPresent).count()).isEqualTo(1);
            assertThat(claimed.stream().filter(Optional::isPresent).findFirst().orElseThrow().orElseThrow().payment().id()).isEqualTo(original.id());
        }
    }

    @Test
    void draftSavedWithANumericCurrencyIsConvertedBeforeItIsSigned() {
        var actor = access.authenticate("valid", "rest");
        var draft = payments.create(actor, "old-draft", valid("OLD-NUMERIC"));
        sql.update("UPDATE payment.payments SET instruction = jsonb_set(instruction, '{currency}', '\"980\"'), content_hash = repeat('0', 64) WHERE payment_id = ?", draft.id());
        assertThat(paymentReads.get(actor, draft.id()).data().currency()).isEqualTo("980");
        var ready = payments.ready(actor, "old-ready", draft.id(), draft.revision());
        assertThat(ready.data().currency()).isEqualTo("UAH");
        assertThat(ready.contentHash()).as("the hash covers the converted content").isEqualTo(draft.contentHash());

        var order = orders.create(actor, "numeric-order", "Оренда", numeric(rent(3)));
        assertThat(order.data().payment().currency()).isEqualTo("UAH");
    }
    private static StandingOrderData numeric(StandingOrderData order) {
        var p = order.payment();
        return new StandingOrderData(new PaymentData(p.type(), p.sourceAccountId(), p.destinationAccountId(), p.documentNumber(), p.documentDate(), p.valueDate(), p.amountMinor(),
                "980", p.purpose(), p.beneficiary(), p.taxes(), p.actualPayer(), p.actualBeneficiary(), p.swift(), p.regulatory(), p.domestic()), order.schedule());
    }

    @Test
    void internalAndFeeAccountChecksRejectWrongIdentityCurrencyStatusAndTenant() {
        var actor = access.authenticate("valid", "rest");
        var normal = valid("INTERNAL");
        var internal = new PaymentData(PaymentType.INTERNAL, SOURCE, DESTINATION, normal.documentNumber(), normal.documentDate(),
                normal.valueDate(), normal.amountMinor(), "UAH", normal.purpose(), null, List.of(), null, null, null);
        assertThat(access.checkAccounts(actor, internal).allowed()).isTrue();
        destinationClient = OTHER_CLIENT.toString();
        assertThat(access.checkAccounts(actor, internal).allowed()).isFalse();
        destinationClient = CLIENT.toString(); destinationCurrency = "USD";
        assertThat(access.checkAccounts(actor, internal).allowed()).isFalse();
        destinationCurrency = "UAH"; destinationStatus = AccountStatus.ACCOUNT_STATUS_BLOCKED;
        assertThat(access.checkAccounts(actor, internal).allowed()).isFalse();
        destinationStatus = AccountStatus.ACCOUNT_STATUS_ACTIVE; destinationEcho = SOURCE.toString();
        assertThatThrownBy(() -> access.checkAccounts(actor, internal)).isInstanceOfSatisfying(PaymentProblem.class,
                e -> assertThat(e.code()).isEqualTo("INVALID_ACCOUNT_RESPONSE"));
        destinationEcho = null;
        var swift = new PaymentData(PaymentType.SWIFT, SOURCE, null, "SWIFT", normal.documentDate(), normal.valueDate(),
                100L, "USD", "Services", null, List.of(), null, null, new SwiftDetails("DEUTDEFF", "Frankfurt", "SHAR", DESTINATION, "TRADE", List.of()));
        assertThat(access.checkAccounts(actor, swift).allowed()).isTrue();
        destinationCurrency = "USD";
        assertThat(access.checkAccounts(actor, swift).allowed()).isFalse();
    }

    @Test
    void backofficeBrowsesAcrossClientsFiltersPagesReadsHistoryAndAttributesReadsWithoutCorporateImpersonation() throws Exception {
        var actor = new PaymentActor(USER, PROFILE, CLIENT, "valid", DELEGATED);
        var created = payments.create(actor, "employee-read", valid("BO-READ"));
        var otherData = new PaymentData(PaymentType.SWIFT, SOURCE, null, "OTHER", null, null, 98765L, "USD", "Draft",
                null, List.of(), null, null, null);
        var other = sql.queryForObject("insert into payment.payments(client_id,created_by,instruction,state,content_hash,created_at,updated_at) "
                        + "values(?,?,?::jsonb,'DRAFT',?,now(),now()) returning payment_id", UUID.class,
                OTHER_CLIENT, USER, json.writeValueAsString(otherData), "b".repeat(64));
        membership = permission = false; // Employee reads must not enter the corporate permission path.
        var employee = backofficeStub(backofficeCertificate);
        var listRequest = ua.obs.payment.api.v1.BackofficeListPaymentsRequest.newBuilder().setEmployeeId(EMPLOYEE.toString());
        var all = employee.listPayments(listRequest.setSize(1).build());
        assertThat(all.getPaymentsCount()).isEqualTo(1);
        assertThat(all.getHasNext()).isTrue();
        var second = employee.listPayments(listRequest.setPage(1).build());
        assertThat(second.getPaymentsCount()).isEqualTo(1);
        assertThat(second.getHasNext()).isFalse();
        assertThat(all.getPayments(0).getId()).isNotEqualTo(second.getPayments(0).getId());
        var filtered = employee.listPayments(listRequest.setPage(0).setSize(50).setClientId(CLIENT.toString())
                .setState(ua.obs.payment.api.v1.PaymentState.PAYMENT_STATE_DRAFT)
                .setType(ua.obs.payment.api.v1.PaymentType.PAYMENT_TYPE_DOMESTIC).setCurrency("UAH")
                .setCreatedFrom(timestamp(created.createdAt().minusSeconds(1)))
                .setCreatedTo(timestamp(created.createdAt().plusSeconds(1))).build());
        assertThat(filtered.getPaymentsList()).extracting(ua.obs.payment.api.v1.Payment::getId).containsExactly(created.id().toString());
        assertThat(employee.listPayments(listRequest.setCurrency("USD").build()).getPaymentsCount()).isZero();
        var read = employee.readPayment(ua.obs.payment.api.v1.BackofficeReadPaymentRequest.newBuilder()
                .setEmployeeId(EMPLOYEE.toString()).setPaymentId(other.toString()).setClientId(OTHER_CLIENT.toString()).build());
        assertThat(read.getClientId()).isEqualTo(OTHER_CLIENT.toString());
        assertThat(read.getData().getAmountMinor()).isEqualTo(98765);
        var eventPage = employee.listHistory(ua.obs.payment.api.v1.BackofficeListHistoryRequest.newBuilder()
                .setEmployeeId(EMPLOYEE.toString()).setPaymentId(created.id().toString()).setClientId(CLIENT.toString()).build());
        assertThat(eventPage.getEventsList()).extracting(ua.obs.payment.api.v1.PaymentHistory::getOperation).containsExactly("CREATE");
        assertThat(eventPage.getSize()).isEqualTo(50);
        assertThat(eventPage.getHasNext()).isFalse();
        assertThatThrownBy(() -> employee.readPayment(ua.obs.payment.api.v1.BackofficeReadPaymentRequest.newBuilder()
                .setEmployeeId(EMPLOYEE.toString()).setPaymentId(created.id().toString()).setClientId(OTHER_CLIENT.toString()).build()))
                .isInstanceOfSatisfying(StatusRuntimeException.class, failure -> assertThat(failure.getStatus().getCode()).isEqualTo(Status.Code.NOT_FOUND));
        assertThat(sql.queryForObject("select count(*) from payment.backoffice_read_audit where employee_id=? and workload=?", Long.class,
                EMPLOYEE, BACKOFFICE)).isEqualTo(6);
        assertThat(sql.queryForObject("select count(*) from payment.payments", Long.class)).isEqualTo(2);
        assertThat(sql.queryForObject("select revision from payment.payments where payment_id=?", Long.class, created.id())).isEqualTo(created.revision());
        assertThat(sql.queryForObject("select count(*) from payment.payment_history", Long.class)).isEqualTo(1);
    }

    @Test
    void backofficeGrpcRejectsInvalidQueriesEmployeeIdsAndOtherWorkloads() throws Exception {
        var employee = backofficeStub(backofficeCertificate);
        var request = ua.obs.payment.api.v1.BackofficeListPaymentsRequest.newBuilder().setEmployeeId(EMPLOYEE.toString());
        for (var invalid : List.of(request.clone().clearEmployeeId().build(), request.clone().setEmployeeId("not-an-employee").build(),
                request.clone().setSize(0).build(), request.clone().setPage(10001).build(),
                request.clone().setType(ua.obs.payment.api.v1.PaymentType.PAYMENT_TYPE_UNSPECIFIED).build(),
                request.clone().setCurrency("").build(), request.clone().setCreatedFrom(timestamp(Instant.now()))
                        .setCreatedTo(timestamp(Instant.now().minusSeconds(5))).build(),
                request.clone().setCreatedFrom(com.google.protobuf.Timestamp.newBuilder().setNanos(-1)).build())) {
            assertThatThrownBy(() -> employee.listPayments(invalid)).isInstanceOfSatisfying(StatusRuntimeException.class,
                    failure -> assertThat(failure.getStatus().getCode()).isEqualTo(Status.Code.INVALID_ARGUMENT));
        }
        for (var leaf : List.of(clientCertificate, signerCertificate, bankCertificate, unknownCertificate))
            assertThatThrownBy(() -> backofficeStub(leaf).listPayments(request.build())).isInstanceOfSatisfying(StatusRuntimeException.class,
                    failure -> assertThat(failure.getStatus().getCode()).isEqualTo(Status.Code.PERMISSION_DENIED));
        assertThatThrownBy(() -> stub(backofficeCertificate).readPayment(ua.obs.payment.api.v1.ReadPaymentRequest.newBuilder()
                .setCorporateContextToken("valid").setPaymentId(UUID.randomUUID().toString()).build()))
                .isInstanceOfSatisfying(StatusRuntimeException.class, failure -> assertThat(failure.getStatus().getCode()).isEqualTo(Status.Code.PERMISSION_DENIED));
        assertThat(sql.queryForObject("select count(*) from payment.backoffice_read_audit", Long.class)).isZero();
    }

    private ua.obs.payment.api.v1.PaymentBackofficeServiceGrpc.PaymentBackofficeServiceBlockingStub backofficeStub(TlsTestMaterial.Leaf leaf) throws Exception {
        var tls = GrpcSslContexts.forClient().trustManager(pki.authority.toFile()).keyManager(leaf.certificate().toFile(), leaf.key().toFile()).build();
        var channel = NettyChannelBuilder.forAddress("localhost", grpc.getPort()).sslContext(tls).build();
        channels.add(channel);
        return ua.obs.payment.api.v1.PaymentBackofficeServiceGrpc.newBlockingStub(channel).withDeadlineAfter(10, TimeUnit.SECONDS);
    }
    private static com.google.protobuf.Timestamp timestamp(Instant value) {
        return com.google.protobuf.Timestamp.newBuilder().setSeconds(value.getEpochSecond()).setNanos(value.getNano()).build();
    }

    private PaymentSnapshot queued(PaymentActor actor, String name) {
        var created = payments.create(actor, name + "-create", valid(name));
        var ready = payments.ready(actor, name + "-ready", created.id(), created.revision());
        var authorized = payments.authorize(CLIENT, created.id(), ready.revision(), ready.contentHash(), name+"-auth-ref", name+"-auth", AUTHORIZER);
        return payments.submit(actor, name + "-send", created.id(), authorized.revision());
    }
    @Test
    void disabledSandboxRejectsTestAuthorizationAndPreviouslyAuthorizedTestSubmission() {
        var actor=access.authenticate("valid","rest");
        var draft=payments.create(actor,"sandbox-block-create",valid("SANDBOX"));
        var ready=payments.ready(actor,"sandbox-block-ready",draft.id(),draft.revision());
        String reference="esign-test:01991df1-1000-7000-8000-000000000001";
        assertThatThrownBy(()->payments.authorize(CLIENT,draft.id(),ready.revision(),ready.contentHash(),reference,"test-auth",AUTHORIZER))
                .hasMessage("TEST_SIGNING_DISABLED");
        assertThat(paymentReads.get(actor,draft.id()).state()).isEqualTo(PaymentState.READY);
        var authorized=payments.authorize(CLIENT,draft.id(),ready.revision(),ready.contentHash(),"normal-reference","normal-auth",AUTHORIZER);
        // Represents a persisted test payment after the environment has disabled test signing.
        sql.update("UPDATE payment.payments SET authorization_reference=? WHERE payment_id=?",reference,draft.id());
        assertThatThrownBy(()->payments.submit(actor,"test-send",draft.id(),authorized.revision()))
                .hasMessage("TEST_SIGNING_DISABLED");
        assertThat(paymentReads.get(actor,draft.id()).state()).isEqualTo(PaymentState.AUTHORIZED);
        assertThat(sql.queryForObject("SELECT count(*) FROM payment.dispatch_outbox WHERE payment_id=?",Integer.class,draft.id())).isZero();
    }
    private String replaceResult(PaymentActor actor, PaymentSnapshot p, String key, String number) {
        try { payments.replace(actor, key, p.id(), p.revision(), valid(number)); return "OK"; }
        catch (PaymentProblem problem) { return problem.code(); }
    }
    private static PaymentData valid(String number) {
        var today = LocalDate.now(ZoneId.of("Europe/Kyiv"));
        return new PaymentData(PaymentType.DOMESTIC, SOURCE, null, number, today, today, 12345L, "UAH", "Оплата послуг",
                new Party("UA713223130000026000999010090", "ТОВ Одержувач", "12345678", "322313", "Банк", "UA", null, "U", "USRC", null),
                List.of(), null, null, null);
    }
    private HttpResponse<String> request(String method, String path, String token, String key, Object body) throws Exception {
        var builder = HttpRequest.newBuilder(URI.create("http://localhost:" + httpPort + path));
        if (token != null) builder.header("Authorization", "Bearer " + token);
        if (key != null) builder.header("Idempotency-Key", key);
        builder.header("Content-Type", "application/json");
        builder.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)));
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }
    private ua.obs.payment.api.v1.PaymentServiceGrpc.PaymentServiceBlockingStub stub(TlsTestMaterial.Leaf leaf) throws Exception {
        var tls = GrpcSslContexts.forClient().trustManager(pki.authority.toFile()).keyManager(leaf.certificate().toFile(), leaf.key().toFile()).build();
        var channel = NettyChannelBuilder.forAddress("localhost", grpc.getPort()).sslContext(tls).build();
        channels.add(channel);
        return ua.obs.payment.api.v1.PaymentServiceGrpc.newBlockingStub(channel).withDeadlineAfter(10, TimeUnit.SECONDS);
    }
    private static <T> void reply(T value, StreamObserver<T> observer) { observer.onNext(value); observer.onCompleted(); }
    private static boolean unavailable(StreamObserver<?> observer) {
        if (!dependencyUnavailable) return false;
        observer.onError(Status.UNAVAILABLE.asRuntimeException()); return true;
    }
    private static final class AuthStub extends AccessContextServiceGrpc.AccessContextServiceImplBase {
        @Override public void resolveAccessContext(ResolveAccessContextRequest r, StreamObserver<ResolveAccessContextResponse> o) {
            if (unavailable(o)) return;
            if (!List.of("valid", "other").contains(r.getAccessToken())) { o.onError(Status.UNAUTHENTICATED.asRuntimeException()); return; }
            assertThat(r.getExpectedAudience()).isEqualTo("obs-corporate-api");
            reply(ResolveAccessContextResponse.newBuilder().setUserId(USER.toString()).setProfileId(("other".equals(r.getAccessToken()) ? UUID.fromString("01991df1-1000-7000-8000-000000000008") : PROFILE).toString())
                    .setSessionId("01991df1-1000-7000-8000-000000000007")
                    .setLegalEntityId(("other".equals(r.getAccessToken()) ? OTHER_CLIENT : CLIENT).toString()).build(), o);
        }
    }
    private static final class AccessStub extends CorporateProfileAccessServiceGrpc.CorporateProfileAccessServiceImplBase {
        @Override public void resolveProfileAccess(ResolveProfileAccessRequest r, StreamObserver<ResolveProfileAccessResponse> o) {
            if (unavailable(o)) return;
            reply(ResolveProfileAccessResponse.newBuilder().setAllowed(membership).setUserId(USER.toString())
                    .setProfileId(r.getProfileId()).setLegalEntityId((PROFILE.toString().equals(r.getProfileId()) ? CLIENT : OTHER_CLIENT).toString()).build(), o);
        }
        @Override public void listAccessibleProfiles(ListAccessibleProfilesRequest r, StreamObserver<ListAccessibleProfilesResponse> o) {
            if (unavailable(o)) return;
            reply(ListAccessibleProfilesResponse.newBuilder().addProfiles(AccessibleProfile.newBuilder().setProfileId(PROFILE.toString()).setLegalEntityId(CLIENT.toString()).setLegalEntityDisplayName("Перша"))
                    .addProfiles(AccessibleProfile.newBuilder().setProfileId("01991df1-1000-7000-8000-000000000008").setLegalEntityId(OTHER_CLIENT.toString()).setLegalEntityDisplayName("Друга")).build(), o);
        }
        @Override public void checkProfilePermission(CheckProfilePermissionRequest r, StreamObserver<CheckProfilePermissionResponse> o) {
            if (unavailable(o)) return;
            reply(CheckProfilePermissionResponse.newBuilder().setAllowed(permission).build(), o);
        }
    }
    private static final class AccountStub extends AccountServiceGrpc.AccountServiceImplBase {
        @Override public void readAccount(ReadAccountRequest request, StreamObserver<Account> observer) {
            if (unavailable(observer)) return;
            reply(Account.newBuilder().setId(destinationEcho == null ? request.getAccountId() : destinationEcho).setRevision(3)
                    .setData(AccountDetails.newBuilder().setClientId(destinationClient)
                            .setCurrencyCode(destinationCurrency).setStatus(destinationStatus)).build(), observer);
        }
        @Override public void checkPaymentForUser(CheckPaymentForUserRequest r, StreamObserver<PaymentDecision> o) {
            if (unavailable(o)) return;
            checkedCurrency = r.getCurrencyCode();
            reply(PaymentDecision.newBuilder().setAllowed(sourceAllowed).setCode(sourceAllowed ? "ALLOWED" : "LIMIT_EXCEEDED")
                    .setAccountRevision(3).setPolicyRevision(2).build(), o);
        }
        @Override public void readAccountForUser(ReadAccountForUserRequest r, StreamObserver<Account> o) {
            if (unavailable(o)) return;
            reply(Account.newBuilder().setId(destinationEcho == null ? r.getAccountId() : destinationEcho).setRevision(3).setData(AccountDetails.newBuilder()
                    .setClientId(destinationClient).setCurrencyCode(destinationCurrency).setStatus(destinationStatus)
                    .setAccountNumber("UA713223130000026000999010090").setCompanyName("ТОВ Власник")).build(), o);
        }
        @Override public void listAccountsForUser(ListAccountsForUserRequest r, StreamObserver<AccountPage> o) {
            if (unavailable(o)) return;
            boolean first = r.getPageToken().isEmpty();
            var page = AccountPage.newBuilder().addAccounts(Account.newBuilder().setId((first ? SOURCE : DESTINATION).toString()).setRevision(3).setData(AccountDetails.newBuilder()
                    .setClientId(CLIENT.toString()).setCurrencyCode("UAH").setStatus(AccountStatus.ACCOUNT_STATUS_ACTIVE)
                    .setAccountNumber(first ? "UA023223130000000000000000029" : "UA713223130000026000999010090").setCompanyName("ТОВ Власник")));
            if (first) page.setNextPageToken("second");
            reply(page.build(), o);
        }
        @Override public void checkAccessForUser(CheckAccessForUserRequest r, StreamObserver<AccessDecision> o) {
            reply(AccessDecision.newBuilder().setAllowed(sourceAllowed).build(), o);
        }
    }
}
