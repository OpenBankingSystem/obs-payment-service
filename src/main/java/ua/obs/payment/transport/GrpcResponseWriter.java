package ua.obs.payment.transport;

import io.grpc.Status;
import io.grpc.stub.StreamObserver;
import java.util.function.Supplier;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;
import ua.obs.payment.audit.ServiceAudit;
import ua.obs.payment.domain.PaymentProblem;

/** Completes unary responses and owns transport failure/audit handling. */
@Component
public final class GrpcResponseWriter {
    private final ServiceAudit auditEvents;

    public GrpcResponseWriter(ServiceAudit auditEvents) { this.auditEvents = auditEvents; }

    public <T> void payment(StreamObserver<T> observer, Supplier<T> action) {
        respond(observer, GrpcFailurePolicy.PAYMENT, action);
    }

    public <T> void accountOperation(StreamObserver<T> observer, Supplier<T> action) {
        respond(observer, GrpcFailurePolicy.ACCOUNT_OPERATION, action);
    }

    public <T> void backoffice(StreamObserver<T> observer, Supplier<T> action) {
        respond(observer, GrpcFailurePolicy.BACKOFFICE, action);
    }

    public <T> void paymentMutation(StreamObserver<T> observer, String action, String operation, Supplier<T> supplier) {
        mutation(observer, GrpcFailurePolicy.PAYMENT, action, operation, supplier);
    }

    public <T> void accountOperationMutation(StreamObserver<T> observer, String action, String operation, Supplier<T> supplier) {
        mutation(observer, GrpcFailurePolicy.ACCOUNT_OPERATION, action, operation, supplier);
    }

    private static <T> void respond(StreamObserver<T> observer, GrpcFailurePolicy policy, Supplier<T> action) {
        try {
            GrpcRequestContext.workload();
            observer.onNext(action.get());
            observer.onCompleted();
        } catch (PaymentProblem problem) {
            Status status = policy.status(problem);
            observer.onError(status.withDescription(status == Status.INTERNAL ? "INTERNAL_ERROR" : problem.code()).asRuntimeException());
        } catch (DataAccessException failure) {
            Status status = policy.persistenceConflict(failure) ? Status.ABORTED : Status.UNAVAILABLE;
            observer.onError(status.withDescription(status == Status.ABORTED ? "PERSISTENCE_CONFLICT" : "PERSISTENCE_UNAVAILABLE").asRuntimeException());
        } catch (RuntimeException failure) {
            observer.onError(Status.INTERNAL.withDescription("INTERNAL_ERROR").asRuntimeException());
        }
    }

    private <T> void mutation(StreamObserver<T> observer, GrpcFailurePolicy policy, String action, String operation, Supplier<T> supplier) {
        boolean ownScope = !auditEvents.active();
        if (ownScope) auditEvents.enter(auditEvents.context());
        try {
            respond(observer, policy, () -> {
                try { return supplier.get(); }
                catch (RuntimeException rejected) {
                    auditEvents.transportFailure(action, operation, rejected);
                    throw rejected;
                }
            });
        } finally {
            if (ownScope) auditEvents.exit();
        }
    }
}
