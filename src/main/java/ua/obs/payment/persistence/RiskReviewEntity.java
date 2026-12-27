package ua.obs.payment.persistence;
import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;
/** A held payment and the anti-fraud assessment that will decide it. */
@Entity @Table(name = "risk_reviews", schema = "payment")
public class RiskReviewEntity implements org.springframework.data.domain.Persistable<UUID> {
    @Id @Column(name = "payment_id") private UUID paymentId;
    @Column(name = "assessment_id", nullable = false) private UUID assessmentId;
    @Column(name = "next_check_at", nullable = false) private Instant nextCheckAt;
    @Column(name = "created_at", nullable = false) private Instant createdAt;
    @Column(name = "resolved_at") private Instant resolvedAt;
    @Transient private boolean created;
    protected RiskReviewEntity() { }
    public RiskReviewEntity(UUID paymentId, UUID assessmentId, Instant nextCheckAt, Instant now) {
        this.paymentId = paymentId; this.assessmentId = assessmentId; this.nextCheckAt = nextCheckAt; createdAt = now; created = true;
    }
    @Override public UUID getId() { return paymentId; }
    @Override public boolean isNew() { return created; }
    public UUID getAssessmentId() { return assessmentId; }
    public boolean isResolved() { return resolvedAt != null; }
    public void postpone(Instant until) { nextCheckAt = until; }
    public void resolve(Instant now) { resolvedAt = now; }
}
