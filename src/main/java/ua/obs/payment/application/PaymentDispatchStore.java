package ua.obs.payment.application;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ua.obs.payment.domain.*;
import ua.obs.payment.integration.BankResult;
import ua.obs.payment.persistence.*;
import java.time.*;
import java.util.*;

/** Short database transactions surround dispatch; the network call must happen outside them. */
@Service
@Transactional
public class PaymentDispatchStore {
    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(PaymentDispatchStore.class);
    private final ua.obs.payment.audit.ServiceAudit auditEvents;
    private final DispatchOutboxRepository outbox;
    private final PaymentRepository payments;
    private final PaymentHistoryRepository history;
    private final PaymentCodec codec;
    private final Clock clock;
    private final Duration leaseDuration;
    private final Duration retryDelay;
    private final int maxAttempts;
    private final Duration reconcileDelay;
    public PaymentDispatchStore(DispatchOutboxRepository outbox, PaymentRepository payments, PaymentHistoryRepository history,
            PaymentCodec codec, Clock clock,
            @Value("${payment.dispatch.lease-duration:PT2M}") Duration leaseDuration,
            @Value("${payment.dispatch.retry-delay:PT5S}") Duration retryDelay,
            @Value("${payment.dispatch.max-attempts:8}") int maxAttempts,
            @Value("${payment.dispatch.reconcile-delay:PT15M}") Duration reconcileDelay,
            ua.obs.payment.audit.ServiceAudit auditEvents) {
        if (leaseDuration.isNegative() || leaseDuration.isZero() || leaseDuration.compareTo(Duration.ofHours(1)) > 0
                || retryDelay.isNegative() || retryDelay.compareTo(Duration.ofHours(1)) > 0 || maxAttempts < 1 || maxAttempts > 100
                || reconcileDelay.compareTo(Duration.ofSeconds(10)) < 0 || reconcileDelay.compareTo(Duration.ofHours(24)) > 0)
            throw new IllegalArgumentException("Invalid payment dispatch settings");
        this.outbox = outbox; this.payments = payments; this.history = history; this.codec = codec; this.clock = clock;
        this.leaseDuration = leaseDuration; this.retryDelay = retryDelay; this.maxAttempts = maxAttempts;
        this.reconcileDelay = reconcileDelay;
        this.auditEvents = auditEvents;
    }
    @ua.obs.payment.audit.AuditAttempt(action="PAYMENT_DISPATCHED", operation="SUBMIT", resourceType="PAYMENT",job="payment-dispatcher")
    public Optional<DispatchClaim> claim() {
        var now = clock.instant(); var due = outbox.claimDue(now);
        if (due.isEmpty()) return Optional.empty();
        var dispatch = due.get(); var payment = payments.lockForDispatch(dispatch.getPaymentId()).orElseThrow();
        var from = payment.getState();
        if (from == PaymentState.OUTCOME_UNKNOWN) {
            // A lookup only: the state and the revision the customer sees change when the bank answers.
            var token = UUID.randomUUID(); dispatch.claim(token, now.plus(leaseDuration), now);
            return Optional.of(new DispatchClaim(codec.snapshot(payment), token, dispatch.getAssessmentId(), true));
        }
        if (from != PaymentState.QUEUED && from != PaymentState.SENDING) {
            dispatch.done("INVALID_PAYMENT_STATE", now);
            auditEvents.outcome(ua.obs.payment.audit.AuditContext.system("payment-dispatcher").withClient(payment.getClientId()),"PAYMENT_DISPATCH_FAILED","SUBMIT","PAYMENT",payment.getId(),payment.getRevision(),"FAILED","INVALID_PAYMENT_STATE");
            return Optional.empty();
        }
        if (dispatch.getAttempts() >= maxAttempts && dispatch.isReconciliationRequired()) {
            unknown(payment, dispatch, "DISPATCH_ATTEMPTS_EXHAUSTED", now, now); return Optional.empty();
        }
        if (dispatch.getAttempts() >= maxAttempts) {
            dispatch.done("DISPATCH_ATTEMPTS_EXHAUSTED", now); dispatch.allowRetry(); payment.fail("DISPATCH_ATTEMPTS_EXHAUSTED", now);
            audit(payment, from, "DISPATCH_FAILED", "DISPATCH_ATTEMPTS_EXHAUSTED", now); return Optional.empty();
        }
        var token = UUID.randomUUID(); dispatch.claim(token, now.plus(leaseDuration), now);
        // The same UETR is reused by every later attempt, like the bank deduplication key.
        if (payment.getUetr() == null && codec.data(payment.getInstruction()).type() == PaymentType.SWIFT) payment.assignUetr(UUID.randomUUID());
        payment.transition(PaymentState.SENDING, now);
        audit(payment, from, from == PaymentState.SENDING ? "DISPATCH_RECOVER" : "DISPATCH_CLAIM", null, now);
        return Optional.of(new DispatchClaim(codec.snapshot(payment), token, dispatch.getAssessmentId(), dispatch.isReconciliationRequired()));
    }
    /** Fence the old lease after preflight. Only this new lease may submit and persist the result. */
    public Optional<DispatchClaim> startSubmission(DispatchClaim claim) {
        var dispatch = outbox.lockByPaymentId(claim.payment().id()).orElseThrow();
        var payment = payments.lockForDispatch(dispatch.getPaymentId()).orElseThrow();
        var now = clock.instant();
        if (!dispatch.ownedBy(claim.leaseToken(), now) || payment.getState() != PaymentState.SENDING
                || payment.getRevision() != claim.payment().revision()) return Optional.empty();
        var token = UUID.randomUUID();
        dispatch.startSubmission(token, now.plus(leaseDuration), now);
        return Optional.of(new DispatchClaim(claim.payment(), token, dispatch.getAssessmentId(), true));
    }

    /** No money was sent. Retry controls separately from delivery, including on a configuration outage. */
    public void defer(DispatchClaim claim, String code) {
        var dispatch = outbox.lockByPaymentId(claim.payment().id()).orElseThrow();
        var payment = payments.lockForDispatch(dispatch.getPaymentId()).orElseThrow();
        var now = clock.instant();
        if (!dispatch.ownedBy(claim.leaseToken(), now) || payment.getState() != PaymentState.SENDING) return;
        dispatch.deferChecks(now.plusSeconds(30), code, now);
        payment.transition(PaymentState.QUEUED, now);
        audit(payment, PaymentState.SENDING, "DISPATCH_DEFERRED", code, now);
    }

    @ua.obs.payment.audit.AuditAttempt(action="PAYMENT_DISPATCHED", operation="SUBMIT", resourceType="PAYMENT",job="payment-dispatcher")
    public boolean complete(DispatchClaim claim, BankResult result) {
        if (claim == null || claim.payment() == null || claim.leaseToken() == null) return false;
        var found = outbox.lockByPaymentId(claim.payment().id());
        if (found.isEmpty()) return false;
        var dispatch = found.get();
        if (!dispatch.ownedBy(claim.leaseToken(), clock.instant())) return false;
        var payment = payments.lockForDispatch(dispatch.getPaymentId()).orElseThrow();
        var now = clock.instant();
        var from = payment.getState();
        if (!dispatch.ownedBy(claim.leaseToken(), now) || from != PaymentState.SENDING && from != PaymentState.OUTCOME_UNKNOWN) return false;
        if (result == null) result = BankResult.retry("BANK_UNAVAILABLE");
        if (result.accepted() && (result.retryable() || !validBankId(result.bankPaymentId()))) result = BankResult.retry("BANK_INVALID_RESPONSE");
        if (result.accepted()) {
            if (result.uetr() != null && payment.getUetr() != null) payment.assignUetr(result.uetr());
            payment.sent(result.bankPaymentId(), now); dispatch.done(null, now);
            audit(payment, from, "DISPATCH_ACCEPTED", null, now);
        } else {
            var code = PaymentErrorCodes.safeCode(result.code(), "BANK_DISPATCH_FAILED");
            if (result.retryable() && from == PaymentState.OUTCOME_UNKNOWN) dispatch.keepAsking(now.plus(reconcileDelay), code, now);
            else if (result.retryable() && dispatch.getAttempts() < maxAttempts) {
                long factor = 1L << Math.min(20, Math.max(0, dispatch.getAttempts() - 1));
                var delay = retryDelay.multipliedBy(factor); if (delay.compareTo(Duration.ofHours(1)) > 0) delay = Duration.ofHours(1);
                dispatch.retry(now.plus(delay), code, now); payment.transition(PaymentState.QUEUED, now);
                audit(payment, PaymentState.SENDING, "DISPATCH_RETRY", code, now);
            } else if (result.retryable()) unknown(payment, dispatch, code, now.plus(reconcileDelay), now);
            else {
                dispatch.done(code, now); payment.fail(code, now);
                audit(payment, from, "DISPATCH_FAILED", code, now);
            }
        }
        return true;
    }
    /** The bank guarantees that it never took the payment. Sending it so much later is a person's decision, not ours. */
    @ua.obs.payment.audit.AuditAttempt(action="PAYMENT_DISPATCHED", operation="SUBMIT", resourceType="PAYMENT",job="payment-dispatcher")
    public boolean notAccepted(DispatchClaim claim) {
        var dispatch = outbox.lockByPaymentId(claim.payment().id()).orElseThrow();
        var payment = payments.lockForDispatch(dispatch.getPaymentId()).orElseThrow();
        var now = clock.instant();
        if (!dispatch.ownedBy(claim.leaseToken(), now) || payment.getState() != PaymentState.OUTCOME_UNKNOWN) return false;
        dispatch.done("DISPATCH_ATTEMPTS_EXHAUSTED", now); dispatch.allowRetry(); payment.fail("DISPATCH_ATTEMPTS_EXHAUSTED", now);
        audit(payment, PaymentState.OUTCOME_UNKNOWN, "DISPATCH_FAILED", "DISPATCH_ATTEMPTS_EXHAUSTED", now);
        return true;
    }
    private void unknown(PaymentEntity payment, DispatchOutboxEntity dispatch, String code, Instant next, Instant now) {
        var from = payment.getState();
        dispatch.keepAsking(next, code, now); payment.unknown(now);
        audit(payment, from, "DISPATCH_UNKNOWN", "BANK_OUTCOME_UNKNOWN", now);
        log.warn("Bank outcome of payment {} is unknown; lookups continue and the bank should be asked", payment.getId());
    }
    private void audit(PaymentEntity payment, PaymentState from, String operation, String code, Instant now) {
        payments.flush(); history.save(new PaymentHistoryEntity(payment, from, operation, "payment-dispatcher", code, now));
        auditEvents.outcome(ua.obs.payment.audit.AuditContext.system("payment-dispatcher").withClient(payment.getClientId()),"PAYMENT_"+operation,"UPDATE","PAYMENT",payment.getId(),payment.getRevision(),code==null?"SUCCESS":"FAILED",code);
    }
    private static boolean validBankId(String bankId) { return bankId != null && !bankId.isBlank() && bankId.equals(bankId.strip()) && bankId.length() <= 255 && bankId.codePoints().noneMatch(Character::isISOControl); }
}
