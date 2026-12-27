package ua.obs.payment.transport;

import org.springframework.stereotype.Component;
import ua.obs.payment.audit.ServiceAudit;
import ua.obs.payment.domain.PaymentActor;
import ua.obs.payment.domain.PaymentProblem;
import ua.obs.payment.integration.PaymentAccess;

/** Resolves the authenticated identities shared by payment gRPC endpoints. */
@Component
public final class GrpcRequestContext {
    private final PaymentAccess access;
    private final ServiceAudit auditEvents;

    public GrpcRequestContext(PaymentAccess access, ServiceAudit auditEvents) {
        this.access = access;
        this.auditEvents = auditEvents;
    }

    public PaymentActor actor(String token) {
        if (token == null || token.isBlank() || token.length() > 8192 || token.chars().anyMatch(Character::isWhitespace)) {
            throw new PaymentProblem(401, "INVALID_ACCESS_TOKEN");
        }
        var actor = access.authenticate(token, workload());
        if (actor == null) throw new PaymentProblem(503, "INVALID_ACCESS_CONTEXT");
        if (auditEvents.active()) auditEvents.enrich(auditEvents.identity(actor));
        return actor;
    }

    public static String workload() {
        String workload = PaymentWorkloadGuard.IDENTITY.get();
        if (workload == null) throw new PaymentProblem(401, "WORKLOAD_AUTHENTICATION_REQUIRED");
        return workload;
    }
}
