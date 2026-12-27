package ua.obs.payment.domain;
import java.util.Set;
public enum BatchCommand {
    READY(Set.of(PaymentState.DRAFT)),
    SUBMIT(Set.of(PaymentState.AUTHORIZED)),
    CANCEL(Set.of(PaymentState.DRAFT, PaymentState.READY, PaymentState.AUTHORIZED, PaymentState.UNDER_REVIEW));
    private final Set<PaymentState> from;
    BatchCommand(Set<PaymentState> from) { this.from = from; }
    public boolean applies(PaymentState state) { return from.contains(state); }
}
