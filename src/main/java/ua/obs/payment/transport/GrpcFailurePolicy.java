package ua.obs.payment.transport;

import io.grpc.Status;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.dao.PessimisticLockingFailureException;
import ua.obs.payment.domain.PaymentProblem;

/** Keeps each published gRPC service's error contract explicit. */
enum GrpcFailurePolicy {
    PAYMENT, ACCOUNT_OPERATION, BACKOFFICE;

    Status status(PaymentProblem problem) {
        return switch (problem.httpStatus()) {
            case 400 -> Status.INVALID_ARGUMENT;
            case 401 -> Status.UNAUTHENTICATED;
            case 403 -> Status.PERMISSION_DENIED;
            case 404 -> Status.NOT_FOUND;
            case 409 -> this == BACKOFFICE ? Status.INTERNAL
                    : this == PAYMENT && "INVALID_PAYMENT_STATE".equals(problem.code())
                            ? Status.FAILED_PRECONDITION : Status.ABORTED;
            case 412, 422 -> this == BACKOFFICE ? Status.INTERNAL : Status.FAILED_PRECONDITION;
            case 502, 503, 504 -> this == BACKOFFICE ? Status.INTERNAL : Status.UNAVAILABLE;
            default -> Status.INTERNAL;
        };
    }

    boolean persistenceConflict(RuntimeException failure) {
        return this != BACKOFFICE && (failure instanceof DataIntegrityViolationException
                || failure instanceof PessimisticLockingFailureException
                || this == PAYMENT && failure instanceof OptimisticLockingFailureException);
    }
}
