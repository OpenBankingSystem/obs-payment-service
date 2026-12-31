package ua.obs.payment.dispatch;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import ua.obs.payment.application.PaymentDispatchStore;
import ua.obs.payment.application.DispatchClaim;
import ua.obs.payment.application.PaymentCodec;
import ua.obs.payment.domain.PaymentProblem;
import ua.obs.payment.integration.PaymentAccess;
import ua.obs.payment.integration.BankLookup;
import ua.obs.payment.integration.antifraud.PaymentRisk;
import ua.obs.payment.integration.compliance.PaymentScreening;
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
    private final PaymentScreening screening;
    private final PaymentRisk risk;
    private final PaymentAccess access;
    private final PaymentCodec codec;
    public PaymentDispatcher(PaymentDispatchStore store, BankGateway bank, ua.obs.payment.application.StandingOrders orders,
            PaymentScreening screening, PaymentRisk risk, PaymentAccess access, PaymentCodec codec,
            @org.springframework.beans.factory.annotation.Value("${payment.dispatch.lease-duration:PT2M}") java.time.Duration lease,
            @org.springframework.beans.factory.annotation.Value("${payment.bank.deadline-ms:10000}") long deadlineMs,
            @org.springframework.beans.factory.annotation.Value("${payment.dispatch.poll-interval-ms:1000}") long pollIntervalMs) {
        if (lease.toMillis() <= deadlineMs + 1000 || pollIntervalMs < 100 || pollIntervalMs > 60000)
            throw new IllegalArgumentException("Dispatch lease must exceed bank deadline by at least one second; polling must be 100..60000 ms");
        this.store = store; this.bank = bank; this.orders = orders;
        this.screening = screening; this.risk = risk; this.access = access; this.codec = codec;
    }

    @Scheduled(fixedDelayString = "${payment.dispatch.poll-interval-ms:1000}")
    public void dispatch() {
        // Bound each tick to avoid monopolizing a scheduler on a large backlog.
        for (int i = 0; i < 20; i++) {
            var claimed = store.claim();
            if (claimed.isEmpty()) return;
            process(claimed.get());
        }
    }

    private void process(DispatchClaim claim) {
        var payment = claim.payment();
        // Discover an existing acceptance even if the customer has since been blocked.
        // A status read can never initiate a new transfer.
        if (claim.reconciliationRequired()) {
            BankLookup status;
            try { status = bank.lookup(payment); }
            catch (RuntimeException unavailable) { status = BankLookup.Status.UNKNOWN; }
            if (status != BankLookup.Status.NOT_ACCEPTED) {
                BankResult result = switch (status) {
                    case BankLookup.Accepted found -> new BankResult(true, found.bankPaymentId(), "BANK_ACCEPTED", false, found.uetr());
                    case BankLookup.Status.REJECTED -> new BankResult(false, null, "BANK_REJECTED", false);
                    case null, default -> BankResult.retry("BANK_OUTCOME_UNKNOWN");
                };
                store.complete(claim, result);
                return;
            }
        }
        // Attempts ended long ago, so the customer must decide whether the payment is still wanted.
        if (payment.state() == ua.obs.payment.domain.PaymentState.OUTCOME_UNKNOWN) {
            store.notAccepted(claim);
            return;
        }
        BankGateway.Prepared submission;
        try {
            var data = payment.data();
            if (!payment.contentHash().equals(codec.hash(data))) throw new PaymentProblem(409, "CONTENT_HASH_MISMATCH");
            access.requireActiveAccount(payment.clientId(), data.sourceAccountId(), data.currency());
            if (data.destinationAccountId() != null)
                access.requireActiveAccount(payment.clientId(), data.destinationAccountId(), data.currency());
            submission = bank.prepare(payment, orders.mandate(payment.id()));
            if (submission == null) throw new PaymentProblem(503, "BANK_CONNECTOR_UNAVAILABLE");
            screening.requireClear(payment.clientId(), payment.id(), data);
            if (!risk.permitsDispatch(payment, claim.assessmentId())) throw new PaymentProblem(409, "SECURITY_REVIEW_DECLINED");
        } catch (PaymentProblem problem) {
            switch (problem.code()) {
                case "SECURITY_REVIEW_DECLINED", "CONTENT_HASH_MISMATCH", "INVALID_SIGNING_EVIDENCE", "TEST_SIGNING_DISABLED" ->
                        store.complete(claim, new BankResult(false, null, problem.code(), false));
                case "PAYMENT_UNDER_REVIEW", "COMPLIANCE_UNAVAILABLE", "SECURITY_REVIEW_UNAVAILABLE" ->
                        store.defer(claim, "SECURITY_REVIEW_PENDING");
                case "ACCOUNT_DENIED" -> store.defer(claim, "DISPATCH_ACCOUNT_BLOCKED");
                default -> store.defer(claim, "DISPATCH_CONTROL_UNAVAILABLE");
            }
            return;
        } catch (RuntimeException unavailable) {
            log.warn("Dispatch controls unavailable for payment {}", payment.id());
            store.defer(claim, "DISPATCH_CONTROL_UNAVAILABLE");
            return;
        }
        // Recheck lease after network calls and commit the uncertain-outcome marker BEFORE the bank call.
        var live = store.startSubmission(claim);
        if (live.isEmpty()) return;
        BankResult result;
        try { result = submission.submit(); }
        catch (RuntimeException uncertain) {
            log.warn("Bank call failed for payment {}", payment.id());
            result = BankResult.retry("BANK_CONNECTOR_UNAVAILABLE");
        }
        store.complete(live.get(), result);
    }
}
