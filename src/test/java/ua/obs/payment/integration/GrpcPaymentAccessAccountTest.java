package ua.obs.payment.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.grpc.Server;
import io.grpc.Grpc;
import io.grpc.ServerCall;
import io.grpc.ServerCallHandler;
import io.grpc.ServerInterceptor;
import io.grpc.Status;
import io.grpc.netty.GrpcSslContexts;
import io.grpc.netty.NettyServerBuilder;
import io.grpc.stub.StreamObserver;
import io.netty.handler.ssl.ClientAuth;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import ua.obs.payment.domain.PaymentActor;
import ua.obs.payment.domain.DomesticDetails;
import ua.obs.payment.domain.Party;
import ua.obs.payment.domain.PaymentCategory;
import ua.obs.payment.domain.PaymentData;
import ua.obs.payment.domain.PaymentProblem;
import ua.obs.payment.domain.PaymentType;
import ua.obs.payment.domain.TransferPriority;
import ua.obs.payment.integration.accountwire.Account;
import ua.obs.payment.integration.accountwire.AccountDetails;
import ua.obs.payment.integration.accountwire.AccountServiceGrpc;
import ua.obs.payment.integration.accountwire.AccountStatus;
import ua.obs.payment.integration.accountwire.CheckPaymentForUserRequest;
import ua.obs.payment.integration.accountwire.PaymentDecision;
import ua.obs.payment.integration.accountwire.ReadAccountForUserRequest;
import ua.obs.payment.integration.accountwire.ReadAccountRequest;
import ua.obs.payment.testsupport.TlsTestMaterial;

/** Verifies delegated and machine account reads against a real mutually authenticated gRPC server. */
class GrpcPaymentAccessAccountTest {
    private static final UUID CLIENT = UUID.fromString("01900000-0000-7000-8000-000000000001");
    private static final UUID ACCOUNT = UUID.fromString("01900000-0000-7000-8000-000000000002");
    private static final UUID OTHER = UUID.fromString("01900000-0000-7000-8000-000000000003");
    private static final String IBAN = "UA713223130000026000999010090";
    private static final PaymentActor ACTOR = new PaymentActor(OTHER, OTHER, CLIENT, "corporate-token", "rest");
    private static TlsTestMaterial tls;
    private static TlsTestMaterial.Leaf serverCertificate;
    private static TlsTestMaterial.Leaf clientCertificate;
    private static TlsTestMaterial.Leaf readerCertificate;
    private final AtomicReference<String> callerIdentity = new AtomicReference<>();
    private final AtomicReference<Account> response = new AtomicReference<>();
    private final AtomicReference<Status> failure = new AtomicReference<>();
    private final AtomicReference<ReadAccountForUserRequest> delegated = new AtomicReference<>();
    private final AtomicReference<ReadAccountRequest> machine = new AtomicReference<>();
    private Server server;
    private ExternalCalls calls;
    private GrpcPaymentAccess gateway;

    @BeforeAll static void keys() throws Exception {
        tls = new TlsTestMaterial();
        serverCertificate = tls.leaf("account-service", "spiffe://obs.test/account-service");
        clientCertificate = tls.leaf("payment-service", "spiffe://obs.test/payment-service");
        readerCertificate = tls.leaf("payment-bank-reader", "spiffe://obs.test/payment-bank-reader");
    }

    @AfterAll static void cleanupKeys() throws Exception { tls.close(); }

    @BeforeEach void setup() throws Exception {
        response.set(snapshot());
        server = NettyServerBuilder.forPort(0).sslContext(GrpcSslContexts.forServer(
                        serverCertificate.certificate().toFile(), serverCertificate.key().toFile())
                .trustManager(tls.authority.toFile()).clientAuth(ClientAuth.REQUIRE).build())
                .intercept(new ServerInterceptor() {
                    @Override public <ReqT, RespT> ServerCall.Listener<ReqT> interceptCall(ServerCall<ReqT, RespT> call,
                            io.grpc.Metadata headers, ServerCallHandler<ReqT, RespT> next) {
                        try { callerIdentity.set(call.getAttributes().get(Grpc.TRANSPORT_ATTR_SSL_SESSION).getPeerPrincipal().getName()); }
                        catch (javax.net.ssl.SSLPeerUnverifiedException exception) { throw new AssertionError(exception); }
                        return next.startCall(call, headers);
                    }
                })
                .addService(new AccountServiceGrpc.AccountServiceImplBase() {
                    @Override public void readAccountForUser(ReadAccountForUserRequest request, StreamObserver<Account> observer) {
                        delegated.set(request);
                        reply(observer);
                    }
                    @Override public void readAccount(ReadAccountRequest request, StreamObserver<Account> observer) {
                        machine.set(request);
                        reply(observer);
                    }
                    @Override public void checkPaymentForUser(CheckPaymentForUserRequest request,
                                                              StreamObserver<PaymentDecision> observer) {
                        observer.onNext(PaymentDecision.newBuilder().setAllowed(true)
                                .setAccountRevision(3).setPolicyRevision(2).build());
                        observer.onCompleted();
                    }
                    private void reply(StreamObserver<Account> observer) {
                        if (failure.get() != null) observer.onError(failure.get().withDescription("private diagnostic").asRuntimeException());
                        else { observer.onNext(response.get()); observer.onCompleted(); }
                    }
                }).build().start();
        calls = new ExternalCalls();
        String target = "localhost:" + server.getPort();
        gateway = new GrpcPaymentAccess(new DependencyProperties(target, target, target,
                clientCertificate.certificate().toString(), clientCertificate.key().toString(), tls.authority.toString(),
                readerCertificate.certificate().toString(), readerCertificate.key().toString(), tls.authority.toString()), calls);
    }

    @AfterEach void cleanup() throws Exception {
        gateway.close();
        calls.close();
        server.shutdownNow().awaitTermination(5, TimeUnit.SECONDS);
    }

    @Test void delegatedReadsUseUserTokenAndRetainAccountHistoryAndBalancePresence() {
        assertThat(gateway.readAccount(ACTOR, ACCOUNT))
                .isEqualTo(new PaymentAccount(ACCOUNT, IBAN, "ТОВ Приклад", "UAH", 0L));
        assertThat(delegated.get().getCorporateContextToken()).isEqualTo(ACTOR.token());
        assertThat(delegated.get().getAccountId()).isEqualTo(ACCOUNT.toString());
        assertThat(machine.get()).isNull();
        assertThat(callerIdentity.get()).contains("CN=payment-service");
        response.set(snapshot().toBuilder().setData(snapshot().getData().toBuilder()
                .clearBalance().setStatus(AccountStatus.ACCOUNT_STATUS_CLOSED)).build());
        assertThat(gateway.readAccount(ACTOR, ACCOUNT).balanceMinor()).isNull();
        response.set(snapshot().toBuilder().setData(snapshot().getData().toBuilder().setBalance(-1234)).build());
        assertThat(gateway.readAccount(ACTOR, ACCOUNT).balanceMinor()).isEqualTo(-1234);
    }

    @Test void delegatedReadRejectsForeignAccountsAndMalformedSnapshots() {
        response.set(snapshot().toBuilder().setData(snapshot().getData().toBuilder().setClientId(OTHER.toString())).build());
        expect(403, "ACCOUNT_DENIED", () -> gateway.readAccount(ACTOR, ACCOUNT));
        for (var invalid : List.of(Account.getDefaultInstance(), snapshot().toBuilder().setId(OTHER.toString()).build(),
                snapshot().toBuilder().setRevision(0).build(), snapshot().toBuilder().clearData().build(),
                snapshot().toBuilder().setData(snapshot().getData().toBuilder().setCurrencyCode("ZZZ")).build(),
                snapshot().toBuilder().setData(snapshot().getData().toBuilder().setCurrencyNumericCode(840)).build())) {
            response.set(invalid);
            expect(503, "INVALID_ACCOUNT_RESPONSE", () -> gateway.readAccount(ACTOR, ACCOUNT));
        }
    }

    @Test void delegatedReadMapsFailuresWithoutDisclosingDependencyDiagnostics() {
        failure.set(Status.UNAUTHENTICATED);
        expect(401, "INVALID_ACCESS_TOKEN", () -> gateway.readAccount(ACTOR, ACCOUNT));
        for (var status : List.of(Status.NOT_FOUND, Status.PERMISSION_DENIED)) {
            failure.set(status);
            expect(403, "ACCOUNT_DENIED", () -> gateway.readAccount(ACTOR, ACCOUNT));
        }
        failure.set(Status.UNAVAILABLE);
        expect(503, "ACCOUNT_SERVICE_UNAVAILABLE", () -> gateway.readAccount(ACTOR, ACCOUNT));
        expect(401, "AUTHENTICATION_REQUIRED", () -> gateway.readAccount(null, ACCOUNT));
        expect(400, "INVALID_ACCOUNT_ID", () -> gateway.readAccount(ACTOR, null));
    }

    @Test void machineOperationsUseExplicitTenantAndAllowBackfillForBlockedAndClosedAccounts() {
        gateway.requireOperationAccount(CLIENT, ACCOUNT, "UAH");
        assertThat(machine.get().getClientId()).isEqualTo(CLIENT.toString());
        assertThat(machine.get().getAccountId()).isEqualTo(ACCOUNT.toString());
        assertThat(delegated.get()).isNull();
        assertThat(callerIdentity.get()).contains("CN=payment-bank-reader");
        for (var historical : List.of(AccountStatus.ACCOUNT_STATUS_BLOCKED, AccountStatus.ACCOUNT_STATUS_CLOSED)) {
            response.set(snapshot().toBuilder().setData(snapshot().getData().toBuilder().setStatus(historical)).build());
            gateway.requireOperationAccount(CLIENT, ACCOUNT, "UAH");
        }
        for (var denied : List.of(snapshot().getData().toBuilder().setClientId(OTHER.toString()),
                snapshot().getData().toBuilder().setCurrencyCode("USD").setCurrencyNumericCode(840))) {
            response.set(snapshot().toBuilder().setData(denied).build());
            expect(403, "OPERATION_ACCOUNT_DENIED", () -> gateway.requireOperationAccount(CLIENT, ACCOUNT, "UAH"));
        }
        response.set(snapshot().toBuilder().setRevision(0).build());
        expect(503, "INVALID_ACCOUNT_RESPONSE", () -> gateway.requireOperationAccount(CLIENT, ACCOUNT, "UAH"));
        response.set(snapshot().toBuilder().setData(snapshot().getData().toBuilder().setStatus(AccountStatus.ACCOUNT_STATUS_UNSPECIFIED)).build());
        expect(503, "INVALID_ACCOUNT_RESPONSE", () -> gateway.requireOperationAccount(CLIENT, ACCOUNT, "UAH"));
        for (var status : List.of(Status.NOT_FOUND, Status.PERMISSION_DENIED)) {
            failure.set(status);
            expect(403, "OPERATION_ACCOUNT_DENIED", () -> gateway.requireOperationAccount(CLIENT, ACCOUNT, "UAH"));
        }
        failure.set(Status.UNAUTHENTICATED);
        expect(503, "ACCOUNT_SERVICE_UNAVAILABLE", () -> gateway.requireOperationAccount(CLIENT, ACCOUNT, "UAH"));
        expect(400, "INVALID_OPERATION_ACCOUNT", () -> gateway.requireOperationAccount(CLIENT, ACCOUNT, "ZZZ"));
    }

    @Test void existingInternalValidationContinuesToReturnAccountDenials() {
        response.set(snapshot().toBuilder().setData(snapshot().getData().toBuilder().setClientId(OTHER.toString())).build());
        var payment = new PaymentData(PaymentType.INTERNAL, OTHER, ACCOUNT, "DOC", LocalDate.of(2026, 10, 11),
                LocalDate.of(2026, 10, 11), 100L, "UAH", "Between accounts", null, List.of(), null, null, null);
        assertThat(gateway.checkAccounts(ACTOR, payment).code()).isEqualTo("DESTINATION_ACCOUNT_DENIED");
    }

    @Test void ownAccountMetadataCannotRedirectPaymentAwayFromTheCanonicalDestination() {
        assertThat(gateway.checkAccounts(ACTOR, ownAccountPayment(IBAN)).allowed()).isTrue();
        for (String deniedIban : List.of("UA953223130000020630198001920", "UA003223130000026000999010090")) {
            var result = gateway.checkAccounts(ACTOR, ownAccountPayment(deniedIban));
            assertThat(result.allowed()).isFalse();
            assertThat(result.code()).isEqualTo("DESTINATION_ACCOUNT_DENIED");
            assertThat(result.accountRevision()).isEqualTo(3);
            assertThat(result.policyRevision()).isEqualTo(2);
        }
        assertThat(gateway.checkAccounts(ACTOR, ownAccountPayment(null)).code()).isEqualTo("DESTINATION_ACCOUNT_DENIED");
        response.set(snapshot().toBuilder().setData(snapshot().getData().toBuilder().setAccountNumber("")).build());
        assertThat(gateway.checkAccounts(ACTOR, ownAccountPayment(IBAN)).code()).isEqualTo("DESTINATION_ACCOUNT_DENIED");
    }

    private static PaymentData ownAccountPayment(String iban) {
        var beneficiary = iban == null ? null : new Party(iban, "ТОВ Приклад", null, null, null, "UA", null);
        return new PaymentData(PaymentType.INTERNAL, OTHER, ACCOUNT, "OWN", LocalDate.of(2026, 10, 11),
                LocalDate.of(2026, 10, 11), 100L, "UAH", "Between accounts", beneficiary, List.of(), null, null, null, null,
                new DomesticDetails(PaymentCategory.OWN_ACCOUNTS, TransferPriority.STANDARD, "980", false, 0, 0L));
    }

    private static Account snapshot() {
        return Account.newBuilder().setId(ACCOUNT.toString()).setRevision(3)
                .setData(AccountDetails.newBuilder().setClientId(CLIENT.toString()).setAccountNumber(IBAN)
                        .setCompanyName("ТОВ Приклад").setAccountName("Operating account")
                        .setCurrencyCode("UAH").setCurrencyNumericCode(980).setBalance(0)
                        .setStatus(AccountStatus.ACCOUNT_STATUS_ACTIVE)).build();
    }

    private static void expect(int status, String code, Runnable operation) {
        assertThatThrownBy(operation::run).isInstanceOfSatisfying(PaymentProblem.class, problem -> {
            assertThat(problem.httpStatus()).isEqualTo(status);
            assertThat(problem.code()).isEqualTo(code);
        });
    }
}
