package ua.obs.payment.dispatch;

import java.time.Clock;
import org.slf4j.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import ua.obs.payment.application.*;
import ua.obs.payment.domain.*;
import ua.obs.payment.integration.PaymentAccess;
import ua.obs.payment.integration.antifraud.PaymentRisk;
import ua.obs.payment.integration.compliance.PaymentScreening;

/** Creates scheduled payments on their day and passes them through the same checks as a submitted payment. */
@Component
@ConditionalOnProperty(name = "payment.standing-orders.enabled", havingValue = "true", matchIfMissing = true)
public final class StandingOrderRunner {
    private static final Logger log = LoggerFactory.getLogger(StandingOrderRunner.class);
    private final StandingOrderRuns runs;
    private final PaymentAccess access;
    private final PaymentReferenceChecks reference;
    private final PaymentScreening screening;
    private final PaymentRisk risk;
    private final PaymentTestSigningPolicy testSigning;
    private final Clock clock;
    public StandingOrderRunner(StandingOrderRuns runs, PaymentAccess access, PaymentReferenceChecks reference, PaymentScreening screening, PaymentRisk risk, PaymentTestSigningPolicy testSigning, Clock clock) {
        this.runs = runs; this.access = access; this.reference = reference; this.screening = screening; this.risk = risk; this.testSigning = testSigning; this.clock = clock;
    }
    @Scheduled(fixedDelayString = "${payment.standing-orders.poll-interval-ms:60000}", initialDelayString = "${payment.standing-orders.poll-interval-ms:60000}")
    public void run() {
        for (int i = 0; i < 500 && runs.create(); i++) { /* one order per transaction */ }
        for (var due : runs.due()) {
            try { if (runs.proceed(due)) release(due); }
            catch (PaymentProblem problem) {
                // A refusal by the account service is final; anything unknown or under review is asked again.
                if (problem.httpStatus() == 403) runs.stop(due, "STANDING_ORDER_ACCOUNT_DENIED"); else runs.postpone(due, problem.code());
            } catch (RuntimeException unexpected) {
                log.warn("Scheduled payment {} is postponed: {}", due.paymentId(), unexpected.getClass().getSimpleName());
                runs.postpone(due, null);
            }
        }
    }
    private void release(StandingOrderRuns.Due due) {
        var data = due.data(); testSigning.checkReference(due.reference());
        access.requireActiveAccount(due.clientId(), data.sourceAccountId(), data.currency());
        if (data.destinationAccountId() != null) access.requireActiveAccount(due.clientId(), data.destinationAccountId(), data.currency());
        if (!reference.check(data).issues().isEmpty()) { runs.stop(due, "STANDING_ORDER_REQUISITES_INVALID"); return; }
        screening.requireClear(due.clientId(), due.paymentId(), data);
        runs.release(due, risk.assess(new PaymentRisk.Submission(due.clientId(), due.activatedBy(), due.paymentId(), due.revision(), due.contentHash(), clock.instant(), data)));
    }
}
