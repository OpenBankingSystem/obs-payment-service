package ua.obs.payment.integration.esign;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.google.protobuf.ByteString;
import io.grpc.Server;
import io.grpc.Status;
import io.grpc.netty.GrpcSslContexts;
import io.grpc.netty.NettyServerBuilder;
import io.grpc.stub.StreamObserver;
import io.netty.handler.ssl.ClientAuth;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import ua.obs.payment.domain.PaymentProblem;
import ua.obs.payment.integration.esignwire.AuthorizationEvidence;
import ua.obs.payment.integration.esignwire.EsignServiceGrpc;
import ua.obs.payment.integration.esignwire.ReadAuthorizationRequest;
import ua.obs.payment.testsupport.TlsTestMaterial;

class GrpcAuthorizationEvidenceReaderTest {
    static final UUID CLIENT = UUID.fromString("01900000-0000-7000-8000-000000000001");
    static final UUID REQUEST = UUID.fromString("01900000-0000-7000-8000-000000000002");
    static TlsTestMaterial tls;
    static TlsTestMaterial.Leaf serverCertificate;
    static TlsTestMaterial.Leaf readerCertificate;
    final AtomicReference<ReadAuthorizationRequest> captured = new AtomicReference<>();
    final AtomicReference<AuthorizationEvidence> response = new AtomicReference<>();
    final AtomicReference<Status> failure = new AtomicReference<>();
    final AtomicBoolean neverRespond = new AtomicBoolean();
    final AtomicInteger calls = new AtomicInteger();
    Server server;
    GrpcAuthorizationEvidenceReader reader;

    @BeforeAll static void certificates() throws Exception {
        tls = new TlsTestMaterial();
        serverCertificate = tls.leaf("esign", "spiffe://obs.test/esign");
        readerCertificate = tls.leaf("evidence-reader", "spiffe://obs.test/payment-evidence-reader");
    }
    @AfterAll static void cleanCertificates() throws Exception { tls.close(); }
    @BeforeEach void start() throws Exception {
        response.set(AuthorizationEvidence.newBuilder().setRequestId(REQUEST.toString()).setClientId(CLIENT.toString())
                .setSignedContent(ByteString.copyFromUtf8("{\n  \"purpose\": \"Оплата\\r\\n\"\n}\n")).build());
        server = NettyServerBuilder.forPort(0).sslContext(GrpcSslContexts.forServer(
                        serverCertificate.certificate().toFile(), serverCertificate.key().toFile())
                .trustManager(tls.authority.toFile()).clientAuth(ClientAuth.REQUIRE).build())
                .addService(new EsignServiceGrpc.EsignServiceImplBase() {
                    @Override public void readAuthorization(ReadAuthorizationRequest request, StreamObserver<AuthorizationEvidence> observer) {
                        calls.incrementAndGet(); captured.set(request);
                        if (neverRespond.get()) return;
                        if (failure.get() != null) { observer.onError(failure.get().withDescription("private dependency diagnostic").asRuntimeException()); return; }
                        observer.onNext(response.get()); observer.onCompleted();
                    }
                }).build().start();
        reader = new GrpcAuthorizationEvidenceReader(properties(1500, 16 * 1024 * 1024));
    }
    @AfterEach void stop() throws Exception {
        reader.close(); server.shutdownNow().awaitTermination(5, TimeUnit.SECONDS);
    }

    @Test void readsExactBodyOverVerifiedMutualTlsWithCanonicalMethodAndTenant() {
        assertThat(EsignServiceGrpc.getReadAuthorizationMethod().getFullMethodName())
                .isEqualTo("obs.esign.v1.EsignService/ReadAuthorization");
        assertThat(reader.read(CLIENT, REQUEST)).isEqualTo(response.get());
        assertThat(captured.get().getClientId()).isEqualTo(CLIENT.toString());
        assertThat(captured.get().getRequestId()).isEqualTo(REQUEST.toString());
        assertThat(captured.get().getAllFields().keySet()).noneMatch(field -> field.getName().contains("token"));
        assertThat(reader.read(CLIENT, REQUEST).getSignedContent()).isEqualTo(response.get().getSignedContent());
    }

    @Test void dependencyErrorsAreBoundedSanitizedAndNeverBecomeEvidence() {
        for (Status status : List.of(Status.UNAVAILABLE, Status.UNAUTHENTICATED, Status.PERMISSION_DENIED,
                Status.NOT_FOUND, Status.FAILED_PRECONDITION, Status.RESOURCE_EXHAUSTED)) {
            failure.set(status);
            unavailable(() -> reader.read(CLIENT, REQUEST));
        }
    }

    @Test void oversizedEvidenceFailsBeforeUnboundedAllocation() {
        reader.close(); reader = new GrpcAuthorizationEvidenceReader(properties(1500, 1024));
        response.set(response.get().toBuilder().setSignedContent(ByteString.copyFrom(new byte[2048])).build());
        unavailable(() -> reader.read(CLIENT, REQUEST));
        assertThat(calls.get()).isEqualTo(1);
    }

    @Test void deadlineBoundsAnUnresponsiveSignatureService() {
        reader.close(); reader = new GrpcAuthorizationEvidenceReader(properties(500, 1024));
        neverRespond.set(true);
        long started = System.nanoTime();
        unavailable(() -> reader.read(CLIENT, REQUEST));
        assertThat(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)).isLessThan(3000);
    }

    @Test void untrustedClientAndUnmatchedServerHostnameCannotReadEvidence() throws Exception {
        try (var rogue = new TlsTestMaterial()) {
            var rogueReader = rogue.leaf("rogue-reader");
            reader.close();
            reader = new GrpcAuthorizationEvidenceReader(new EsignReaderProperties("localhost:" + server.getPort(),
                    rogueReader.certificate().toString(), rogueReader.key().toString(), tls.authority.toString(), 1000, 1024));
            unavailable(() -> reader.read(CLIENT, REQUEST));
        }
        reader.close();
        reader = new GrpcAuthorizationEvidenceReader(new EsignReaderProperties("127.0.0.1:" + server.getPort(),
                readerCertificate.certificate().toString(), readerCertificate.key().toString(), tls.authority.toString(), 1000, 1024));
        unavailable(() -> reader.read(CLIENT, REQUEST));
        assertThat(calls.get()).isZero();
    }

    @Test void absentConfigFailsClosedAndPartialInvalidOrUnboundedConfigFailsStartup() {
        var empty = new GrpcAuthorizationEvidenceReader(new EsignReaderProperties(null, null, null, null, 1500, 1024));
        unavailable(() -> empty.read(CLIENT, REQUEST));
        assertThatThrownBy(() -> new GrpcAuthorizationEvidenceReader(new EsignReaderProperties("localhost:9090", null, null, null, 1500, 1024)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new GrpcAuthorizationEvidenceReader(new EsignReaderProperties("localhost:9090", "missing.crt", "missing.key", "missing.ca", 1500, 1024)))
                .isInstanceOf(IllegalStateException.class);
        for (var invalid : List.of(new EsignReaderProperties(null, null, null, null, 0, 1024),
                new EsignReaderProperties(null, null, null, null, 60001, 1024),
                new EsignReaderProperties(null, null, null, null, 1500, 1023),
                new EsignReaderProperties(null, null, null, null, 1500, 128 * 1024 * 1024 + 1))) {
            assertThatThrownBy(() -> new GrpcAuthorizationEvidenceReader(invalid)).isInstanceOf(IllegalArgumentException.class);
        }
        assertThat(calls.get()).isZero();
    }

    private EsignReaderProperties properties(long deadline, int maximum) {
        return new EsignReaderProperties("localhost:" + server.getPort(), readerCertificate.certificate().toString(),
                readerCertificate.key().toString(), tls.authority.toString(), deadline, maximum);
    }
    private static void unavailable(Runnable operation) {
        assertThatThrownBy(operation::run).isInstanceOfSatisfying(PaymentProblem.class, problem -> {
            assertThat(problem.httpStatus()).isEqualTo(503);
            assertThat(problem.code()).isEqualTo("SIGNING_EVIDENCE_UNAVAILABLE");
            assertThat(problem.getMessage()).doesNotContain("private");
        });
    }
}
