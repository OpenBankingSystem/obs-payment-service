package ua.obs.payment.dispatch;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import ua.obs.payment.application.PaymentRiskReviews;
import ua.obs.payment.integration.antifraud.PaymentRisk;
import ua.obs.payment.integration.compliance.PaymentScreening;

/** Asks anti-fraud about held payments; network calls run outside transactions. */
@Component
public final class PaymentRiskReviewer {
    private static final Logger log = LoggerFactory.getLogger(PaymentRiskReviewer.class);
    private final PaymentRiskReviews reviews;
    private final PaymentRisk risk;
    private final PaymentScreening screening;
    public PaymentRiskReviewer(PaymentRiskReviews reviews, PaymentRisk risk, PaymentScreening screening) {
        this.reviews = reviews; this.risk = risk; this.screening = screening;
    }

    @Scheduled(fixedDelayString = "${payment.anti-fraud.poll-interval-ms:5000}", initialDelayString = "${payment.anti-fraud.poll-interval-ms:5000}")
    public void review() {
        for (var held : reviews.due()) {
            try {
                var status = risk.current(held.paymentId(), held.assessmentId()).status();
                if (status == PaymentRisk.Status.PENDING_REVIEW) { reviews.postpone(held); continue; }
                // Sanctions lists may have changed during the review.
                if (status.allowed()) screening.requireClear(held.clientId(), held.paymentId(), held.data());
                reviews.resolve(held, status);
            } catch (RuntimeException undecided) {
                log.warn("Review of payment {} is not resolved yet: {}", held.paymentId(), undecided.getClass().getSimpleName());
                reviews.postpone(held);
            }
        }
    }
}
