package ua.obs.payment.transport;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.google.protobuf.Empty;
import io.grpc.ManagedChannel;
import io.grpc.MethodDescriptor;
import io.grpc.Server;
import io.grpc.ServerServiceDefinition;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.grpc.netty.GrpcSslContexts;
import io.grpc.netty.NettyChannelBuilder;
import io.grpc.netty.NettyServerBuilder;
import io.grpc.protobuf.ProtoUtils;
import io.grpc.stub.ClientCalls;
import io.grpc.stub.ServerCalls;
import io.netty.handler.ssl.ClientAuth;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import ua.obs.payment.testsupport.TlsTestMaterial;

class PaymentWorkloadGuardTest {
    static final String DELEGATE = "spiffe://obs.test/delegate";
    static final String AUTHORIZER = "spiffe://obs.test/authorizer";
    static final String BANK = "spiffe://obs.test/bank";
    static final String BACKOFFICE = "spiffe://obs.test/backoffice";
    static final String SERVICE = "obs.payment.v1.PaymentService";
    static final String BACKOFFICE_SERVICE = "obs.payment.v1.PaymentBackofficeService";
    static final List<String> DELEGATED = List.of("CreatePayment", "CreateUahPayment", "ReplacePayment", "ReadPayment", "ListPayments",
            "ValidatePayment", "MarkReady", "SubmitPayment", "RetryPayment", "CancelPayment", "ListHistory");
    static TlsTestMaterial tls;
    static Server server;
    static TlsTestMaterial.Leaf delegated;
    static TlsTestMaterial.Leaf authorizer;
    static TlsTestMaterial.Leaf bank;
    static TlsTestMaterial.Leaf backoffice;
    static TlsTestMaterial.Leaf unknown;
    static TlsTestMaterial.Leaf ambiguous;
    static TlsTestMaterial.Leaf dnsOnly;

    @BeforeAll static void setup() throws Exception {
        tls = new TlsTestMaterial();
        var serverKey = tls.leaf("payment-server", "spiffe://obs.test/payment");
        delegated = tls.leaf("delegate", DELEGATE);
        authorizer = tls.leaf("authorizer", AUTHORIZER);
        bank = tls.leaf("bank", BANK);
        backoffice = tls.leaf("backoffice", BACKOFFICE);
        unknown = tls.leaf("unknown", "spiffe://obs.test/unknown");
        ambiguous = tls.leaf("ambiguous", AUTHORIZER, DELEGATE);
        dnsOnly = tls.leaf("authorizer-cn-without-spiffe");
        var service = ServerServiceDefinition.builder(SERVICE);
        for (String method : methods()) service.addMethod(descriptor(method), ServerCalls.asyncUnaryCall((request, response) -> {
            assertThat(PaymentWorkloadGuard.IDENTITY.get()).isNotBlank();
            response.onNext(Empty.getDefaultInstance()); response.onCompleted();
        }));
        var employeeReads = ServerServiceDefinition.builder(BACKOFFICE_SERVICE);
        for (String method : List.of("ListPayments", "ReadPayment", "ListHistory", "SubmitPayment"))
            employeeReads.addMethod(descriptor(BACKOFFICE_SERVICE, method), ServerCalls.asyncUnaryCall((request, response) -> {
                assertThat(PaymentWorkloadGuard.IDENTITY.get()).isEqualTo(BACKOFFICE);
                response.onNext(Empty.getDefaultInstance()); response.onCompleted();
            }));
        server = NettyServerBuilder.forPort(0).sslContext(GrpcSslContexts.forServer(serverKey.certificate().toFile(), serverKey.key().toFile())
                        .trustManager(tls.authority.toFile()).clientAuth(ClientAuth.REQUIRE).build())
                .intercept(new PaymentWorkloadGuard(new WorkloadPermissions(Set.of(DELEGATE), Set.of(AUTHORIZER), Set.of(BANK), Set.of(BACKOFFICE)), org.mockito.Mockito.mock(ua.obs.payment.audit.ServiceAudit.class)))
                .addService(service.build()).addService(employeeReads.build()).build().start();
    }

    @AfterAll static void cleanup() throws Exception {
        server.shutdownNow().awaitTermination(5, TimeUnit.SECONDS); tls.close();
    }

    @Test void separatesDelegatedAuthorizerAndBankWorkloadsUsingVerifiedMutualTls() throws Exception {
        var delegateChannel = channel(delegated);
        var authorizeChannel = channel(authorizer);
        var bankChannel = channel(bank);
        try {
            for (String method : DELEGATED) {
                invoke(delegateChannel, method);
                denied(authorizeChannel, method, Status.Code.PERMISSION_DENIED);
                denied(bankChannel, method, Status.Code.PERMISSION_DENIED);
            }
            invoke(authorizeChannel, "AuthorizePayment");
            invoke(bankChannel, "UpdateBankStatus");
            denied(delegateChannel, "AuthorizePayment", Status.Code.PERMISSION_DENIED);
            denied(delegateChannel, "UpdateBankStatus", Status.Code.PERMISSION_DENIED);
            denied(authorizeChannel, "UpdateBankStatus", Status.Code.PERMISSION_DENIED);
            denied(bankChannel, "AuthorizePayment", Status.Code.PERMISSION_DENIED);
            denied(authorizeChannel, "Unknown", Status.Code.PERMISSION_DENIED);
        } finally { close(delegateChannel); close(authorizeChannel); close(bankChannel); }
    }

    @Test void rejectsUnknownAmbiguousAndMissingCertificateIdentity() throws Exception {
        var unauthorized = channel(unknown); var multiple = channel(ambiguous); var missing = channel(dnsOnly);
        try {
            denied(unauthorized, "AuthorizePayment", Status.Code.PERMISSION_DENIED);
            denied(multiple, "AuthorizePayment", Status.Code.UNAUTHENTICATED);
            denied(missing, "AuthorizePayment", Status.Code.UNAUTHENTICATED);
        } finally { close(unauthorized); close(multiple); close(missing); }
    }

    @Test void cannotUsePlaintextOrTlsWithoutClientCertificate() throws Exception {
        var plaintext = NettyChannelBuilder.forAddress("localhost", server.getPort()).usePlaintext().build();
        var noCertificate = NettyChannelBuilder.forAddress("localhost", server.getPort())
                .sslContext(GrpcSslContexts.forClient().trustManager(tls.authority.toFile()).build()).build();
        try {
            assertThatThrownBy(() -> invoke(plaintext, "AuthorizePayment")).isInstanceOf(StatusRuntimeException.class);
            assertThatThrownBy(() -> invoke(noCertificate, "AuthorizePayment")).isInstanceOf(StatusRuntimeException.class);
        } finally { close(plaintext); close(noCertificate); }
    }

    @Test void emptyAllowlistsDenyAllAndConfigurationCannotMixTrustRoles() {
        var empty = new PaymentWorkloadGuard(new WorkloadPermissions(null, null, null), org.mockito.Mockito.mock(ua.obs.payment.audit.ServiceAudit.class));
        for (String method : methods()) assertThat(empty.allowed(DELEGATE, SERVICE + "/" + method)).isFalse();
        assertThatThrownBy(() -> new WorkloadPermissions(Set.of(DELEGATE), Set.of(DELEGATE), null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new WorkloadPermissions(Set.of(DELEGATE), null, Set.of(DELEGATE))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new WorkloadPermissions(null, Set.of(BANK), Set.of(BANK))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new WorkloadPermissions(Set.of("https://obs.test/delegate"), null, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new WorkloadPermissions(Set.of(DELEGATE), null, null, Set.of(DELEGATE))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new WorkloadPermissions(null, Set.of(AUTHORIZER), null, Set.of(AUTHORIZER))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new WorkloadPermissions(null, null, Set.of(BANK), Set.of(BANK))).isInstanceOf(IllegalArgumentException.class);
        assertThat(empty.allowed(BACKOFFICE, BACKOFFICE_SERVICE + "/ListPayments")).isFalse();
        assertThatThrownBy(() -> new WorkloadPermissions(Set.of(DELEGATE), null, null, null, Set.of(DELEGATE))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new WorkloadPermissions(null, Set.of(AUTHORIZER), null, null, Set.of(AUTHORIZER))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new WorkloadPermissions(null, null, Set.of(BANK), null, Set.of(BANK))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new WorkloadPermissions(null, null, null, Set.of(BACKOFFICE), Set.of(BACKOFFICE))).isInstanceOf(IllegalArgumentException.class);
    }

    @Test void employeeReaderCanOnlyUseReadContractAndOtherWorkloadsCannotUseEmployeeReads() throws Exception {
        var employee = channel(backoffice); var delegatedClient = channel(delegated);
        var signer = channel(authorizer); var updater = channel(bank);
        try {
            for (String method : List.of("ListPayments", "ReadPayment", "ListHistory")) {
                invoke(employee, BACKOFFICE_SERVICE, method);
                for (var forbidden : List.of(delegatedClient, signer, updater))
                    assertThatThrownBy(() -> invoke(forbidden, BACKOFFICE_SERVICE, method))
                            .isInstanceOfSatisfying(StatusRuntimeException.class, failure ->
                                    assertThat(failure.getStatus().getCode()).isEqualTo(Status.Code.PERMISSION_DENIED));
            }
            for (String method : methods()) denied(employee, method, Status.Code.PERMISSION_DENIED);
            assertThatThrownBy(() -> invoke(employee, BACKOFFICE_SERVICE, "SubmitPayment"))
                    .isInstanceOfSatisfying(StatusRuntimeException.class, failure ->
                            assertThat(failure.getStatus().getCode()).isEqualTo(Status.Code.PERMISSION_DENIED));
        } finally { close(employee); close(delegatedClient); close(signer); close(updater); }
    }

    private static List<String> methods() {
        var methods = new java.util.ArrayList<>(DELEGATED);
        methods.addAll(List.of("AuthorizePayment", "UpdateBankStatus", "Unknown")); return methods;
    }
    private static ManagedChannel channel(TlsTestMaterial.Leaf key) throws Exception {
        return NettyChannelBuilder.forAddress("localhost", server.getPort()).sslContext(GrpcSslContexts.forClient()
                .trustManager(tls.authority.toFile()).keyManager(key.certificate().toFile(), key.key().toFile()).build()).build();
    }
    private static MethodDescriptor<Empty, Empty> descriptor(String method) {
        return descriptor(SERVICE, method);
    }
    private static MethodDescriptor<Empty, Empty> descriptor(String service, String method) {
        return MethodDescriptor.<Empty, Empty>newBuilder().setType(MethodDescriptor.MethodType.UNARY)
                .setFullMethodName(service + "/" + method).setRequestMarshaller(ProtoUtils.marshaller(Empty.getDefaultInstance()))
                .setResponseMarshaller(ProtoUtils.marshaller(Empty.getDefaultInstance())).build();
    }
    private static void invoke(ManagedChannel channel, String method) {
        invoke(channel, SERVICE, method);
    }
    private static void invoke(ManagedChannel channel, String service, String method) {
        ClientCalls.blockingUnaryCall(channel, descriptor(service, method), io.grpc.CallOptions.DEFAULT.withDeadlineAfter(3, TimeUnit.SECONDS),
                Empty.getDefaultInstance());
    }
    private static void denied(ManagedChannel channel, String method, Status.Code expected) {
        assertThatThrownBy(() -> invoke(channel, method)).isInstanceOfSatisfying(StatusRuntimeException.class,
                failure -> assertThat(failure.getStatus().getCode()).isEqualTo(expected));
    }
    private static void close(ManagedChannel channel) throws Exception { channel.shutdownNow().awaitTermination(5, TimeUnit.SECONDS); }
}
