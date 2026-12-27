package ua.obs.payment.transport;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

import io.grpc.Context;
import io.grpc.Status;
import io.grpc.stub.StreamObserver;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.OptimisticLockingFailureException;
import ua.obs.payment.audit.ServiceAudit;
import ua.obs.payment.domain.PaymentProblem;

class GrpcResponseWriterTest {
    private final ServiceAudit audit = mock(ServiceAudit.class);
    private final GrpcResponseWriter writer = new GrpcResponseWriter(audit);

    @Test void preservesDistinctPublicConflictContracts() {
        var invalidState = new PaymentProblem(409, "INVALID_PAYMENT_STATE");
        assertFailure(observer -> writer.payment(observer, () -> { throw invalidState; }),
                Status.Code.FAILED_PRECONDITION, "INVALID_PAYMENT_STATE");
        assertFailure(observer -> writer.accountOperation(observer, () -> { throw invalidState; }),
                Status.Code.ABORTED, "INVALID_PAYMENT_STATE");
        assertFailure(observer -> writer.backoffice(observer, () -> { throw invalidState; }),
                Status.Code.INTERNAL, "INTERNAL_ERROR");
    }

    @Test void preservesPersistenceConflictAndUnavailableContracts() {
        var conflict = new DataIntegrityViolationException("private database constraint");
        assertFailure(observer -> writer.payment(observer, () -> { throw conflict; }),
                Status.Code.ABORTED, "PERSISTENCE_CONFLICT");
        assertFailure(observer -> writer.accountOperation(observer, () -> { throw conflict; }),
                Status.Code.ABORTED, "PERSISTENCE_CONFLICT");
        assertFailure(observer -> writer.backoffice(observer, () -> { throw conflict; }),
                Status.Code.UNAVAILABLE, "PERSISTENCE_UNAVAILABLE");
        var optimistic = new OptimisticLockingFailureException("private database state");
        assertFailure(observer -> writer.payment(observer, () -> { throw optimistic; }),
                Status.Code.ABORTED, "PERSISTENCE_CONFLICT");
        assertFailure(observer -> writer.accountOperation(observer, () -> { throw optimistic; }),
                Status.Code.UNAVAILABLE, "PERSISTENCE_UNAVAILABLE");
        assertFailure(observer -> writer.payment(observer, () -> { throw new DataAccessResourceFailureException("private connection"); }),
                Status.Code.UNAVAILABLE, "PERSISTENCE_UNAVAILABLE");
    }

    @Test void rejectedMutationRecordsFailureAndClosesOwnedAuditScope() {
        var rejected = new PaymentProblem(403, "PAYMENT_ACCESS_DENIED");
        assertFailure(observer -> writer.paymentMutation(observer, "PAYMENT_CREATED", "CREATE", () -> { throw rejected; }),
                Status.Code.PERMISSION_DENIED, "PAYMENT_ACCESS_DENIED");
        verify(audit).enter(null);
        verify(audit).transportFailure("PAYMENT_CREATED", "CREATE", rejected);
        verify(audit).exit();
    }

    @Test void nestedMutationRetainsExistingAuditScope() {
        when(audit.active()).thenReturn(true);
        var response = new Response<String>();
        inWorkload(() -> writer.accountOperationMutation(response, "ACCOUNT_OPERATION_RECORDED", "CREATE", () -> "recorded"));
        assertThat(response.value).isEqualTo("recorded");
        assertThat(response.completed).isTrue();
        verify(audit, never()).enter(any());
        verify(audit, never()).exit();
        verify(audit, never()).transportFailure(any(), any(), any());
    }

    @Test void missingWorkloadRejectsCallBeforeSupplierRuns() {
        java.util.concurrent.atomic.AtomicBoolean invoked = new java.util.concurrent.atomic.AtomicBoolean();
        java.util.function.Supplier<Object> supplier = () -> {
            invoked.set(true);
            return new Object();
        };
        var response = new Response<Object>();
        writer.payment(response, supplier);
        assertThat(Status.fromThrowable(response.error).getCode()).isEqualTo(Status.Code.UNAUTHENTICATED);
        assertThat(invoked).isFalse();
    }

    private static void assertFailure(Consumer<StreamObserver<String>> call, Status.Code code, String description) {
        var response = new Response<String>();
        inWorkload(() -> call.accept(response));
        assertThat(response.value).isNull();
        assertThat(response.completed).isFalse();
        assertThat(Status.fromThrowable(response.error).getCode()).isEqualTo(code);
        assertThat(Status.fromThrowable(response.error).getDescription()).isEqualTo(description);
    }

    private static void inWorkload(Runnable action) {
        Context.current().withValue(PaymentWorkloadGuard.IDENTITY, "spiffe://obs.test/delegate").run(action);
    }

    private static final class Response<T> implements StreamObserver<T> {
        private T value;
        private Throwable error;
        private boolean completed;
        @Override public void onNext(T value) { this.value = value; }
        @Override public void onError(Throwable error) { this.error = error; }
        @Override public void onCompleted() { completed = true; }
    }
}
