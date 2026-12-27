package ua.obs.payment.application;

import java.time.*;
import java.util.*;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ua.obs.payment.domain.*;
import ua.obs.payment.integration.antifraud.PaymentRisk;
import ua.obs.payment.persistence.*;

/** Short transactions of the scheduler. Checks that call other services run between them. */
@Service
@Transactional
public class StandingOrderRuns {
    private static final String JOB = "standing-orders";
    public record Due(UUID paymentId, UUID clientId, UUID activatedBy, long revision, String contentHash, String reference, PaymentData data) {}
    private final StandingOrderRepository orders;
    private final StandingOrderRunRepository runs;
    private final PaymentRepository payments;
    private final PaymentHistoryRepository history;
    private final PaymentRiskReviews reviews;
    private final WorkingDays days;
    private final PaymentCodec codec;
    private final Clock clock;
    private final ua.obs.payment.audit.ServiceAudit auditEvents;
    public StandingOrderRuns(StandingOrderRepository orders, StandingOrderRunRepository runs, PaymentRepository payments, PaymentHistoryRepository history, PaymentRiskReviews reviews,
            WorkingDays days, PaymentCodec codec, Clock clock, ua.obs.payment.audit.ServiceAudit auditEvents) {
        this.orders = orders; this.runs = runs; this.payments = payments; this.history = history; this.reviews = reviews; this.days = days; this.codec = codec; this.clock = clock; this.auditEvents = auditEvents;
    }
    /** Creates the next due payment of one order; false when nothing is due. */
    public boolean create() {
        var today = days.today(); var found = orders.claimDue(today, PageRequest.of(0, 1));
        if (found.isEmpty()) return false;
        var order = found.getFirst(); var now = clock.instant(); var data = codec.standingOrder(order.getInstruction()); var schedule = data.schedule(); int number = order.getNextNumber();
        // The holiday directory may have been loaded after this date was planned.
        if (schedule.nonWorkingDay() == StandingOrderSchedule.NonWorkingDay.NEXT && !days.working(today)) { order.schedule(number, days.shift(today, schedule.nonWorkingDay()), now); return true; }
        var instruction = data.payment(number, today);
        var payment = new PaymentEntity(order.getClientId(), order.getActivatedBy(), codec.json(instruction), codec.hash(instruction), now);
        payment.authorize(order.getAuthorizationReference(), now); payments.saveAndFlush(payment);
        record(payment, null, "STANDING_ORDER_RUN", null, "PAYMENT_CREATED", "CREATE");
        runs.saveAndFlush(new StandingOrderRunEntity(payment.getId(), order.getId(), number, schedule.date(number), now));
        if (number >= schedule.count()) order.transition(StandingOrderState.COMPLETED, now);
        else order.schedule(number + 1, days.shift(schedule.date(number + 1), schedule.nonWorkingDay()), now);
        return true;
    }
    @Transactional(readOnly = true)
    public List<Due> due() {
        var result = new ArrayList<Due>();
        for (var run : runs.findTop50ByStateAndNextAttemptAtLessThanEqualOrderByNextAttemptAt("PENDING", clock.instant())) {
            var payment = payments.findById(run.getId()).orElseThrow(); var order = orders.findById(run.getOrderId()).orElseThrow();
            result.add(new Due(payment.getId(), payment.getClientId(), order.getActivatedBy(), payment.getRevision(), payment.getContentHash(), payment.getAuthorizationReference(), codec.data(payment.getInstruction())));
        }
        return result;
    }
    /** False when the payment must not go on: the company cancelled it, sent it itself, or stopped the order. */
    public boolean proceed(Due due) {
        var payment = payments.lockForDispatch(due.paymentId()).orElseThrow(); var run = runs.findById(due.paymentId()).orElseThrow();
        if (!run.isPending()) return false;
        if (payment.getState() != PaymentState.AUTHORIZED || payment.getRevision() != due.revision()) { run.done(null); return false; }
        var state = orders.findById(run.getOrderId()).orElseThrow().getState();
        if (state == StandingOrderState.ACTIVE || state == StandingOrderState.COMPLETED) return true;
        payment.transition(PaymentState.CANCELLED, clock.instant()); run.done("STANDING_ORDER_STOPPED");
        record(payment, PaymentState.AUTHORIZED, "CANCEL", null, "PAYMENT_CANCELLED", "CANCEL");
        return false;
    }
    public void release(Due due, PaymentRisk.Assessment assessment) {
        // The order may have been stopped while anti-fraud was deciding.
        if (!proceed(due)) return;
        var payment = payments.lockForDispatch(due.paymentId()).orElseThrow();
        String code = reviews.apply(payment, due.data(), assessment);
        runs.findById(due.paymentId()).orElseThrow().done(code);
        record(payment, PaymentState.AUTHORIZED, "SUBMIT", code, "PAYMENT_SUBMITTED", "SUBMIT");
    }
    public void postpone(Due due, String code) {
        runs.findById(due.paymentId()).filter(StandingOrderRunEntity::isPending).ifPresent(run -> run.postpone(clock.instant().plus(Duration.ofMinutes(5)), PaymentErrorCodes.safeCode(code, "DEPENDENCY_UNAVAILABLE")));
    }
    /** The order cannot work any more, for example its account was closed. Every later payment would fail the same way. */
    public void stop(Due due, String code) {
        if (!proceed(due)) return;
        var payment = payments.lockForDispatch(due.paymentId()).orElseThrow(); var run = runs.findById(due.paymentId()).orElseThrow(); var now = clock.instant();
        payment.fail(code, now); run.done(code); record(payment, PaymentState.AUTHORIZED, "SUBMIT", code, "PAYMENT_SUBMITTED", "SUBMIT");
        var order = orders.lock(run.getOrderId(), due.clientId()).orElseThrow();
        if (order.getState() == StandingOrderState.ACTIVE) { order.stop(code, now); orders.flush();
            auditEvents.outcome(ua.obs.payment.audit.AuditContext.system(JOB).withClient(due.clientId()), "STANDING_ORDER_PAUSED", "UPDATE", "STANDING_ORDER", order.getId(), order.getRevision(), "FAILED", code); }
    }
    private void record(PaymentEntity payment, PaymentState from, String operation, String code, String action, String kind) {
        payments.flush(); history.save(new PaymentHistoryEntity(payment, from, operation, JOB, code, clock.instant()));
        auditEvents.outcome(ua.obs.payment.audit.AuditContext.system(JOB).withClient(payment.getClientId()), action, kind, "PAYMENT", payment.getId(), payment.getRevision(), code == null ? "SUCCESS" : "FAILED", code);
    }
}
