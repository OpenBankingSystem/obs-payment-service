package ua.obs.payment.integration.antifraud;

import java.time.Instant;
import java.util.UUID;
import ua.obs.payment.domain.PaymentData;

/** Fraud decision about a signed payment. Throws 503 when there is no decision: such a payment is never sent. */
public interface PaymentRisk {
    enum Status { CLEARED, PENDING_REVIEW, RELEASED, REJECTED, EXPIRED;
        public boolean allowed() { return this == CLEARED || this == RELEASED; } }
    record Assessment(UUID id, Status status) {}
    record Submission(UUID clientId, UUID userId, UUID paymentId, long revision, String contentHash, Instant requestedAt, PaymentData data) {}

    /** Safe to repeat for the same submission: one decision per payment revision. */
    Assessment assess(Submission submission);
    Assessment current(UUID paymentId, UUID assessmentId);
    /** Checks the original approved assessment against live blocks, without creating a new assessment. */
    boolean permitsDispatch(ua.obs.payment.domain.PaymentSnapshot payment, UUID assessmentId);
}
