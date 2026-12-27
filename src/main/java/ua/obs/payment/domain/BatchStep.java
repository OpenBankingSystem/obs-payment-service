package ua.obs.payment.domain;
import java.util.List;
import java.util.UUID;
/**
 * One portion of a batch command. Repeat with afterPosition = nextAfterPosition until it is null.
 * interruptedBy: a dependency did not answer; nothing after nextAfterPosition was changed.
 */
public record BatchStep(BatchCommand command, List<Item> items, Integer nextAfterPosition, String interruptedBy) {
    public enum Outcome { DONE, SKIPPED, FAILED }
    /** SKIPPED: the payment is in a state this command does not apply to. */
    public record Item(int position, UUID paymentId, Outcome outcome, PaymentState state, long revision, String code, List<ValidationIssue> issues) {}
}
