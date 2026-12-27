package ua.obs.payment.application;

import java.time.Duration;
import java.util.*;
import org.springframework.stereotype.Service;
import ua.obs.payment.domain.*;
import ua.obs.payment.integration.PaymentAccess;

/** Runs the ordinary payment command for each payment in its own transaction, in portions that fit into one HTTP request. */
@Service
public class PaymentBatchCommands {
    private static final int PORTION = 50;
    /** The gateway waits 20 seconds for a response. */
    private static final Duration BUDGET = Duration.ofSeconds(10);
    private final PaymentBatches batches;
    private final PaymentOperations operations;
    private final PaymentAccess access;
    public PaymentBatchCommands(PaymentBatches batches, PaymentOperations operations, PaymentAccess access) { this.batches = batches; this.operations = operations; this.access = access; }

    public BatchStep run(PaymentActor actor, UUID batchId, BatchCommand command, int afterPosition) {
        switch (command) {
            case READY -> PaymentAccessPolicy.require(access, actor, "PAYMENTS_CREATE", "CREATE", null);
            case SUBMIT -> PaymentAccessPolicy.require(access, actor, "PAYMENTS_SEND", "SEND", null);
            case CANCEL -> PaymentAccessPolicy.require(access, actor, "PAYMENTS_CANCEL", "CANCEL", null);
        }
        if (afterPosition < 0) throw new PaymentProblem(400, "INVALID_POSITION");
        // One more than the portion shows whether anything is left.
        var next = batches.next(actor, batchId, afterPosition, PORTION + 1);
        var results = new ArrayList<BatchStep.Item>(); int last = afterPosition; long started = System.nanoTime();
        for (var payment : next.subList(0, Math.min(PORTION, next.size()))) {
            if (!results.isEmpty() && System.nanoTime() - started > BUDGET.toNanos()) return new BatchStep(command, results, last, null);
            try { results.add(apply(actor, command, payment)); }
            catch (PaymentProblem unavailable) {
                if (results.isEmpty()) throw unavailable;
                return new BatchStep(command, results, last, unavailable.code());
            }
            last = payment.position();
        }
        return new BatchStep(command, results, next.size() > PORTION ? last : null, null);
    }
    private BatchStep.Item apply(PaymentActor actor, BatchCommand command, PaymentBatches.Next payment) {
        if (!command.applies(payment.state())) return item(payment, BatchStep.Outcome.SKIPPED, payment.state(), payment.revision(), null, List.of());
        // The key follows the revision, so repeating a portion whose response was lost never acts twice.
        String key = "batch:" + command + ":" + payment.paymentId() + ":" + payment.revision();
        try {
            var result = switch (command) {
                case READY -> operations.ready(actor, key, payment.paymentId(), payment.revision());
                case SUBMIT -> operations.submit(actor, key, payment.paymentId(), payment.revision());
                case CANCEL -> operations.cancel(actor, key, payment.paymentId(), payment.revision());
            };
            return item(payment, BatchStep.Outcome.DONE, result.state(), result.revision(), result.failureCode(), List.of());
        } catch (PaymentValidationProblem invalid) {
            return item(payment, BatchStep.Outcome.FAILED, payment.state(), payment.revision(), invalid.code(), invalid.issues());
        } catch (PaymentProblem problem) {
            if (problem.httpStatus() >= 500 || problem.httpStatus() == 401) throw problem;
            return item(payment, BatchStep.Outcome.FAILED, payment.state(), payment.revision(), problem.code(), List.of());
        }
    }
    private static BatchStep.Item item(PaymentBatches.Next payment, BatchStep.Outcome outcome, PaymentState state, long revision, String code, List<ValidationIssue> issues) {
        return new BatchStep.Item(payment.position(), payment.paymentId(), outcome, state, revision, code, issues);
    }
}
