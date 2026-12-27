package ua.obs.payment.application;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ua.obs.payment.audit.AuditAttempt;
import ua.obs.payment.audit.ServiceAudit;
import ua.obs.payment.domain.*;
import ua.obs.payment.integration.PaymentAccess;
import ua.obs.payment.persistence.PaymentRepository;
import ua.obs.payment.persistence.SwiftTrackingEntity;
import ua.obs.payment.persistence.SwiftTrackingRepository;

/** Journal of a SWIFT payment's route. It never changes the payment: a bank status event is the only source of its outcome. */
@Service
@Transactional
public class SwiftTrackingOperations {
    private static final Instant EARLIEST = Instant.parse("2000-01-01T00:00:00Z");
    private static final Duration MAX_CLOCK_SKEW = Duration.ofMinutes(5);
    private final SwiftTrackingRepository tracking;
    private final PaymentRepository payments;
    private final PaymentAccess access;
    private final PaymentCodec codec;
    private final RequestLocks locks;
    private final Clock clock;
    private final ServiceAudit auditEvents;

    public SwiftTrackingOperations(SwiftTrackingRepository tracking, PaymentRepository payments, PaymentAccess access,
            PaymentCodec codec, RequestLocks locks, Clock clock, ServiceAudit auditEvents) {
        this.tracking = tracking; this.payments = payments; this.access = access; this.codec = codec;
        this.locks = locks; this.clock = clock; this.auditEvents = auditEvents;
    }

    @Transactional(readOnly = true)
    public SwiftTracking get(PaymentActor actor, UUID paymentId) {
        PaymentAccessPolicy.require(access, actor, "PAYMENTS_READ", "READ", paymentId);
        if (paymentId == null) throw new PaymentProblem(400, "INVALID_PAYMENT_ID");
        var payment = payments.findByIdAndClientId(paymentId, actor.clientId())
                .orElseThrow(() -> new PaymentProblem(404, "PAYMENT_NOT_FOUND"));
        if (codec.data(payment.getInstruction()).type() != PaymentType.SWIFT) throw new PaymentProblem(404, "SWIFT_TRACKING_NOT_FOUND");
        var events = tracking.findTop200ByClientIdAndPaymentIdOrderByReportedAtDescIdDesc(actor.clientId(), paymentId)
                .stream().map(SwiftTrackingEntity::snapshot).toList();
        return new SwiftTracking(paymentId, payment.getUetr(), events.isEmpty() ? null : events.getFirst().status(), events);
    }

    /** Banks report steps late and out of order; each is stored once under its permanent event ID. */
    @AuditAttempt(action = "PAYMENT_SWIFT_TRACKED", operation = "UPDATE", resourceType = "PAYMENT", callerIndex = 1)
    public SwiftTrackingEvent record(SwiftTrackingCommand command, String workload) {
        if (workload == null || workload.isBlank() || workload.length() > 200) throw new PaymentProblem(401, "WORKLOAD_AUTHENTICATION_REQUIRED");
        validate(command);
        locks.lock("swift-tracking:" + command.clientId() + ":" + command.eventId());
        var fingerprint = codec.hash(command);
        var existing = tracking.findByClientIdAndEventKey(command.clientId(), command.eventId());
        if (existing.isPresent()) {
            if (!existing.get().getFingerprint().equals(fingerprint)) throw new PaymentProblem(409, "IDEMPOTENCY_CONFLICT");
            return existing.get().snapshot();
        }
        var now = clock.instant();
        if (command.reportedAt().isAfter(now.plus(MAX_CLOCK_SKEW))) throw invalid();
        var payment = payments.findByIdAndClientId(command.paymentId(), command.clientId())
                .orElseThrow(() -> new PaymentProblem(404, "PAYMENT_NOT_FOUND"));
        // Also covers payments of other types and those never submitted: they have no UETR.
        if (!command.uetr().equals(payment.getUetr())) throw new PaymentProblem(409, "SWIFT_UETR_MISMATCH");
        var event = tracking.saveAndFlush(new SwiftTrackingEntity(command, fingerprint, now, workload)).snapshot();
        auditEvents.success(auditEvents.caller(workload, command.clientId()), "PAYMENT_SWIFT_TRACKED", "UPDATE", "PAYMENT",
                payment.getId(), payment.getRevision());
        return event;
    }

    private static void validate(SwiftTrackingCommand command) {
        if (command == null || command.clientId() == null || command.paymentId() == null || command.uetr() == null
                || command.status() == null || command.reportedAt() == null || command.reportedAt().isBefore(EARLIEST)
                || !PaymentRules.validBic(command.agentBic())
                || (command.nextAgentBic() != null && !PaymentRules.validBic(command.nextAgentBic()))
                || (command.reasonCode() != null && !command.reasonCode().matches("[A-Z0-9]{1,8}"))
                || !money(command.amountMinor(), command.currency()) || !money(command.feeMinor(), command.feeCurrency())) throw invalid();
        PaymentRequests.requireKey(command.eventId());
    }
    private static boolean money(Long minor, String currency) {
        if (minor == null || currency == null) return minor == null && currency == null;
        return minor > 0 && currency.matches("[A-Z]{3}") && PaymentRules.validCurrency(currency);
    }
    private static PaymentProblem invalid() { return new PaymentProblem(400, "INVALID_SWIFT_TRACKING"); }
}
