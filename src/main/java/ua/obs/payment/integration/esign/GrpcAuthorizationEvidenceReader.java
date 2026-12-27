package ua.obs.payment.integration.esign;

import io.grpc.ManagedChannel;
import io.grpc.StatusRuntimeException;
import io.grpc.netty.GrpcSslContexts;
import io.grpc.netty.NettyChannelBuilder;
import jakarta.annotation.PreDestroy;
import java.io.File;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.springframework.stereotype.Component;
import ua.obs.payment.domain.PaymentProblem;
import ua.obs.payment.integration.esignwire.AuthorizationEvidence;
import ua.obs.payment.integration.esignwire.EsignServiceGrpc;
import ua.obs.payment.integration.esignwire.ReadAuthorizationRequest;

/** Separate mTLS evidence-reader identity, with bounded response size and deadline. */
@Component
public final class GrpcAuthorizationEvidenceReader implements AuthorizationEvidenceReader {
    private final long deadlineMs;
    private ManagedChannel channel;

    public GrpcAuthorizationEvidenceReader(EsignReaderProperties properties) {
        deadlineMs = properties.deadlineMs();
        if (deadlineMs < 100 || deadlineMs > 60_000 || properties.maxResponseBytes() < 1024
                || properties.maxResponseBytes() > 128 * 1024 * 1024) {
            throw new IllegalArgumentException("Invalid payment.esign deadline or response limit");
        }
        boolean configured = present(properties.address()) || present(properties.certificate())
                || present(properties.privateKey()) || present(properties.ca());
        if (!configured) return;
        if (!present(properties.address()) || !present(properties.certificate())
                || !present(properties.privateKey()) || !present(properties.ca())) {
            throw new IllegalArgumentException("Configure eSign address and all evidence-reader mTLS material together");
        }
        try {
            var tls = GrpcSslContexts.forClient().trustManager(new File(properties.ca()))
                    .keyManager(new File(properties.certificate()), new File(properties.privateKey())).build();
            channel = NettyChannelBuilder.forTarget(properties.address()).sslContext(tls)
                    .maxInboundMessageSize(properties.maxResponseBytes()).disableRetry().build();
        } catch (Exception exception) {
            close();
            throw new IllegalStateException("Invalid eSign evidence-reader mTLS configuration", exception);
        }
    }

    @Override public AuthorizationEvidence read(UUID clientId, UUID requestId) {
        if (clientId == null || requestId == null) throw new PaymentProblem(409, "INVALID_SIGNING_EVIDENCE");
        if (channel == null) throw unavailable();
        try {
            return EsignServiceGrpc.newBlockingStub(channel).withDeadlineAfter(deadlineMs, TimeUnit.MILLISECONDS)
                    .readAuthorization(ReadAuthorizationRequest.newBuilder().setClientId(clientId.toString())
                            .setRequestId(requestId.toString()).build());
        } catch (StatusRuntimeException exception) {
            // Dependency failures do not prove bank non-acceptance. Never disclose upstream diagnostics.
            throw unavailable();
        }
    }

    private static PaymentProblem unavailable() { return new PaymentProblem(503, "SIGNING_EVIDENCE_UNAVAILABLE"); }
    private static boolean present(String value) { return value != null && !value.isBlank(); }
    @PreDestroy public void close() { if (channel != null) channel.shutdownNow(); }
}
