package ua.obs.payment.application;

import java.time.*;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ua.obs.payment.domain.*;
import ua.obs.payment.integration.antifraud.PaymentRisk;
import ua.obs.payment.persistence.*;

/** State changes that follow an anti-fraud decision. Customers see only neutral SECURITY_REVIEW_* codes. */
@Service
@Transactional
public class PaymentRiskReviews {
    static final String DECLINED = "SECURITY_REVIEW_DECLINED", EXPIRED = "SECURITY_REVIEW_EXPIRED";
    public record Held(UUID paymentId, UUID clientId, UUID assessmentId, PaymentData data) {}
    private final RiskReviewRepository reviews;
    private final PaymentRepository payments;
    private final PaymentHistoryRepository history;
    private final DispatchOutboxRepository outbox;
    private final PaymentCodec codec;
    private final Clock clock;
    private final Duration interval;
    private final ua.obs.payment.audit.ServiceAudit auditEvents;
    public PaymentRiskReviews(RiskReviewRepository reviews, PaymentRepository payments, PaymentHistoryRepository history, DispatchOutboxRepository outbox,
            PaymentCodec codec, Clock clock, @Value("${payment.anti-fraud.review-interval:PT30S}") Duration interval, ua.obs.payment.audit.ServiceAudit auditEvents) {
        if (interval.compareTo(Duration.ofSeconds(1)) < 0 || interval.compareTo(Duration.ofHours(1)) > 0)
            throw new IllegalArgumentException("payment.anti-fraud.review-interval must be between 1 second and 1 hour");
        this.reviews = reviews; this.payments = payments; this.history = history; this.outbox = outbox;
        this.codec = codec; this.clock = clock; this.interval = interval; this.auditEvents = auditEvents;
    }

    /** Applies the decision to a payment that is being submitted; returns the failure code, if any. */
    String apply(PaymentEntity payment, PaymentData data, PaymentRisk.Assessment assessment) {
        var now = clock.instant();
        switch (assessment.status()) {
            case CLEARED, RELEASED -> queue(payment, data, assessment.id(), now);
            case PENDING_REVIEW -> {
                payment.transition(PaymentState.UNDER_REVIEW, now);
                reviews.save(new RiskReviewEntity(payment.getId(), assessment.id(), now.plus(interval), now));
                payments.flush();
                // Bank reports count the held payments that still wait for a decision.
                auditEvents.outcome(ua.obs.payment.audit.AuditContext.system("payment-risk-review").withClient(payment.getClientId()),
                        "PAYMENT_REVIEW_STARTED", "UPDATE", "PAYMENT", payment.getId(), payment.getRevision(), "SUCCESS", null);
            }
            case REJECTED -> payment.decline(DECLINED, now);
            case EXPIRED -> payment.decline(EXPIRED, now);
        }
        return payment.getFailureCode();
    }
    @Transactional(readOnly = true)
    public List<Held> due() {
        var held = new ArrayList<Held>();
        for (var review : reviews.findTop50ByResolvedAtIsNullAndNextCheckAtLessThanEqualOrderByNextCheckAt(clock.instant()))
            payments.findById(review.getId()).ifPresent(payment -> held.add(new Held(payment.getId(), payment.getClientId(),
                    review.getAssessmentId(), codec.data(payment.getInstruction()))));
        return held;
    }
    public void postpone(Held held) {
        reviews.findById(held.paymentId()).ifPresent(review -> review.postpone(clock.instant().plus(interval)));
    }
    @ua.obs.payment.audit.AuditAttempt(action="PAYMENT_REVIEW_RESOLVED", operation="UPDATE", resourceType="PAYMENT", job="payment-risk-review")
    public void resolve(Held held, PaymentRisk.Status status) {
        if (status == PaymentRisk.Status.PENDING_REVIEW) throw new IllegalArgumentException("The review is not finished");
        // The payment lock also serializes concurrent workers and a customer's cancellation.
        var payment = payments.lockForDispatch(held.paymentId()).orElseThrow();
        var review = reviews.findById(held.paymentId()).orElseThrow();
        if (review.isResolved()) return;
        var now = clock.instant(); review.resolve(now);
        if (payment.getState() != PaymentState.UNDER_REVIEW) return;
        String code = null;
        if (status.allowed()) queue(payment, codec.data(payment.getInstruction()), review.getAssessmentId(), now);
        else { code = status == PaymentRisk.Status.EXPIRED ? EXPIRED : DECLINED; payment.decline(code, now); }
        payments.flush();
        history.save(new PaymentHistoryEntity(payment, PaymentState.UNDER_REVIEW, code == null ? "REVIEW_RELEASED" : "REVIEW_DECLINED", "payment-risk-review", code, now));
        auditEvents.outcome(ua.obs.payment.audit.AuditContext.system("payment-risk-review").withClient(payment.getClientId()), code == null ? "PAYMENT_REVIEW_RELEASED" : "PAYMENT_REVIEW_DECLINED",
                "UPDATE", "PAYMENT", payment.getId(), payment.getRevision(), code == null ? "SUCCESS" : "FAILED", code);
    }
    private void queue(PaymentEntity payment, PaymentData data, UUID assessmentId, Instant now) {
        payment.transition(PaymentState.QUEUED, now);
        var scheduled = data.documentDate().atStartOfDay(ZoneId.of("Europe/Kyiv")).toInstant();
        outbox.save(new DispatchOutboxEntity(payment.getId(), scheduled.isAfter(now) ? scheduled : now, now,
                Objects.requireNonNull(assessmentId)));
    }
}
