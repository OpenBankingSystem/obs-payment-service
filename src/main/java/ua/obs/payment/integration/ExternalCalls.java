package ua.obs.payment.integration;

import io.grpc.Context;
import jakarta.annotation.PreDestroy;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import org.springframework.core.task.SimpleAsyncTaskExecutor;
import org.springframework.core.task.support.ContextPropagatingTaskDecorator;
import org.springframework.stereotype.Component;
import ua.obs.payment.domain.PaymentProblem;

/** Runs blocking gRPC calls on virtual threads while retaining tracing and gRPC cancellation context. */
@Component
public final class ExternalCalls {
    private final SimpleAsyncTaskExecutor executor;

    public ExternalCalls() {
        executor = new SimpleAsyncTaskExecutor("payment-external-");
        executor.setVirtualThreads(true);
        executor.setTaskDecorator(new ContextPropagatingTaskDecorator());
        executor.setTaskTerminationTimeout(2000);
        executor.setCancelRemainingTasksOnClose(true);
    }

    public <T> T call(Callable<T> operation) {
        var future = executor.submit(Context.current().wrap(operation));
        try {
            return future.get();
        } catch (InterruptedException exception) {
            future.cancel(true);
            Thread.currentThread().interrupt();
            throw new PaymentProblem(503, "ACCESS_SERVICE_UNAVAILABLE");
        } catch (ExecutionException exception) {
            if (exception.getCause() instanceof RuntimeException runtime) throw runtime;
            if (exception.getCause() instanceof Error error) throw error;
            throw new PaymentProblem(503, "ACCESS_SERVICE_UNAVAILABLE");
        }
    }

    @PreDestroy
    public void close() {
        executor.close();
    }
}
