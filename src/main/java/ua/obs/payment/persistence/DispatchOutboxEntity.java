package ua.obs.payment.persistence;
import jakarta.persistence.*;
import org.hibernate.annotations.ColumnDefault;
import org.hibernate.annotations.Generated;
import java.time.Instant;
import java.util.UUID;
@Entity @Table(name = "dispatch_outbox", schema = "payment", uniqueConstraints = @UniqueConstraint(columnNames = "payment_id"))
public class DispatchOutboxEntity {
    @Id @Generated @ColumnDefault("uuidv7()") @Column(name = "dispatch_id") private UUID id;
    @Column(name = "payment_id", nullable = false) private UUID paymentId;
    @Column(nullable = false, length = 16) private String state;
    @Column(nullable = false) private int attempts;
    @Column(name = "retry_allowed", nullable = false) private boolean retryAllowed;
    @Column(name = "assessment_id") private UUID assessmentId;
    @Column(name = "reconciliation_required", nullable = false) private boolean reconciliationRequired;
    @Column(name = "available_at", nullable = false) private Instant availableAt;
    @Column(name = "lease_token") private UUID leaseToken;
    @Column(name = "lease_until") private Instant leaseUntil;
    @Column(name = "last_code", length = 64) private String lastCode;
    @Column(name = "created_at", nullable = false) private Instant createdAt;
    @Column(name = "updated_at", nullable = false) private Instant updatedAt;
    protected DispatchOutboxEntity() { }
    public DispatchOutboxEntity(UUID paymentId, Instant availableAt, Instant now, UUID assessmentId) {
        this.paymentId = paymentId; this.availableAt = availableAt; this.assessmentId = assessmentId;
        state = "PENDING"; createdAt = now; updatedAt = now;
    }
    public UUID getAssessmentId() { return assessmentId; }
    public boolean isReconciliationRequired() { return reconciliationRequired; }
    public boolean ownedBy(UUID token, Instant now) {
        return "LEASED".equals(state) && token != null && token.equals(leaseToken) && leaseUntil.isAfter(now);
    }
    /** Commit this fence before issuing the bank RPC. Even a process crash now requires a lookup. */
    public void startSubmission(UUID token, Instant until, Instant now) {
        reconciliationRequired = true;
        leaseToken = token; leaseUntil = until; updatedAt = now;
    }
    public void deferChecks(Instant next, String code, Instant now) {
        // No bank request was made. Never exhaust the bank retry budget on a control outage.
        attempts--;
        pending(next, code, now);
    }
    public UUID getPaymentId() { return paymentId; }
    public boolean isRetryAllowed() { return retryAllowed; }
    public void allowRetry() { retryAllowed = true; }
    public int getAttempts() { return attempts; }
    public UUID getLeaseToken() { return leaseToken; }
    public Instant getLeaseUntil() { return leaseUntil; }
    public String getState() { return state; }
    public void claim(UUID token, Instant until, Instant now) { state = "LEASED"; attempts++; leaseToken = token; leaseUntil = until; updatedAt = now; }
    public void retry(Instant availableAt, String code, Instant now) {
        reconciliationRequired = true;
        pending(availableAt, code, now);
    }
    /** Attempts are exhausted, but only the bank knows the outcome: keep asking, never send. */
    public void keepAsking(Instant next, String code, Instant now) {
        reconciliationRequired = true;
        pending(next, code, now);
    }
    private void pending(Instant availableAt, String code, Instant now) { state = "PENDING"; retryAllowed = false; this.availableAt = availableAt; lastCode = code; leaseToken = null; leaseUntil = null; updatedAt = now; }
    public void requeue(Instant availableAt, Instant now) {
        attempts = 0; retry(availableAt, null, now);
    }
    public void done(String code, Instant now) { state = "DONE"; retryAllowed = false; lastCode = code; leaseToken = null; leaseUntil = null; updatedAt = now; }
}
