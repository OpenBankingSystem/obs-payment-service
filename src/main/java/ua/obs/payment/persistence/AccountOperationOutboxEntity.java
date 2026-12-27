package ua.obs.payment.persistence;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;
import org.hibernate.annotations.ColumnDefault;
import org.hibernate.annotations.Generated;

/** Pending publication of one immutable movement; the event ID is stable across retries. */
@Entity
@Table(name = "account_operation_outbox", schema = "payment", uniqueConstraints = @UniqueConstraint(columnNames = "operation_id"))
public class AccountOperationOutboxEntity {
    @Id @Generated @ColumnDefault("uuidv7()") @Column(name = "event_id") private UUID id;
    @Column(name = "operation_id", nullable = false) private UUID operationId;
    @Column(nullable = false, length = 12) private String state;
    @Column(nullable = false) private int attempts;
    @Column(name = "available_at", nullable = false) private Instant availableAt;
    @Column(name = "created_at", nullable = false) private Instant createdAt;
    @Column(name = "lease_token") private UUID leaseToken;
    @Column(name = "lease_until") private Instant leaseUntil;
    @Column(name = "published_at") private Instant publishedAt;

    protected AccountOperationOutboxEntity() { }
    public AccountOperationOutboxEntity(UUID operationId, Instant now) {
        this.operationId = operationId; state = "PENDING"; availableAt = now; createdAt = now;
    }

    public UUID getId() { return id; }
    public UUID getOperationId() { return operationId; }
    public int getAttempts() { return attempts; }
    public boolean leasedBy(UUID token, Instant now) {
        return "LEASED".equals(state) && token.equals(leaseToken) && leaseUntil.isAfter(now);
    }
    public void claim(UUID token, Instant until) {
        state = "LEASED"; leaseToken = token; leaseUntil = until;
        if (attempts < Integer.MAX_VALUE) attempts++;
    }
    public void retry(Instant availableAt) { state = "PENDING"; this.availableAt = availableAt; leaseToken = null; leaseUntil = null; }
    public void published(Instant now) { state = "PUBLISHED"; publishedAt = now; leaseToken = null; leaseUntil = null; }
}
