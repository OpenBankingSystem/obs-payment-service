package ua.obs.payment.dispatch;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import ua.obs.payment.application.PaymentDispatchStore;
import ua.obs.payment.integration.BankGateway;
import ua.obs.payment.integration.BankResult;

/** Claims/completes in short transactions; the bank network call runs outside the transaction. */
@Component
@ConditionalOnProperty(name = "payment.dispatch.enabled", havingValue = "true", matchIfMissing = true)
public final class PaymentDispatcher {
    private static final Logger log = LoggerFactory.getLogger(PaymentDispatcher.class);
    private final PaymentDispatchStore store;
    private final BankGateway bank;
    private final ua.obs.payment.application.StandingOrders orders;
    public PaymentDispatcher(PaymentDispatchStore store, BankGateway bank, ua.obs.payment.application.StandingOrders orders,
            @org.springframework.beans.factory.annotation.Value("${payment.dispatch.lease-duration:PT2M}") java.time.Duration lease,
            @org.springframework.beans.factory.annotation.Value("${payment.bank.deadline-ms:10000}") long deadlineMs,
            @org.springframework.beans.factory.annotation.Value("${payment.dispatch.poll-interval-ms:1000}") long pollIntervalMs) {
        if (lease.toMillis() <= deadlineMs + 1000 || pollIntervalMs < 100 || pollIntervalMs > 60000)
            throw new IllegalArgumentException("Dispatch lease must exceed bank deadline by at least one second; polling must be 100..60000 ms");
        this.store = store; this.bank = bank; this.orders = orders;
    }

    @Scheduled(fixedDelayString = "${payment.dispatch.poll-interval-ms:1000}")
    public void dispatch() {
        // Bound each tick to avoid monopolizing a scheduler on a large backlog.
        for (int i = 0; i < 20; i++) {
            var claimed = store.claim();
            if (claimed.isEmpty()) return;
            var claim = claimed.get();
            BankResult result;
            try {
                result = bank.send(claim.payment(), orders.mandate(claim.payment().id()));
                if (result == null) result = BankResult.retry("BANK_CONNECTOR_INVALID_RESPONSE");
            } catch (RuntimeException failure) {
                // Do not log the payment, authorization reference, exception text or bank response.
                log.warn("Bank call failed for payment {}", claim.payment().id());
                result = BankResult.retry("BANK_CONNECTOR_UNAVAILABLE");
            }
            store.complete(claim, result);
        }
    }
}
