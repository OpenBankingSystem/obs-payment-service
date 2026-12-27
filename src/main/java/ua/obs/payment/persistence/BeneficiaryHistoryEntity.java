package ua.obs.payment.persistence;
import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;
import org.hibernate.annotations.*;
import org.hibernate.type.SqlTypes;
import ua.obs.payment.domain.*;
@Entity @Table(name = "beneficiary_history", schema = "payment")
public class BeneficiaryHistoryEntity {
    @Id @Generated @ColumnDefault("uuidv7()") @Column(name = "event_id") private UUID id;
    @Column(name = "beneficiary_id", nullable = false) private UUID beneficiaryId;
    @Column(name = "client_id", nullable = false) private UUID clientId;
    @Column(nullable = false) private long revision;
    @Column(nullable = false, length = 16) private String operation;
    @Column(name = "user_id", nullable = false) private UUID userId;
    @Column(length = 140) private String label;
    @JdbcTypeCode(SqlTypes.JSON) @Column(nullable = false, columnDefinition = "jsonb") private String details;
    @Column(name = "occurred_at", nullable = false) private Instant occurredAt;
    protected BeneficiaryHistoryEntity() { }
    public BeneficiaryHistoryEntity(UUID clientId, BeneficiaryEntity value, String operation, UUID user, Instant now) {
        beneficiaryId = value.getId(); this.clientId = clientId; revision = value.getRevision(); this.operation = operation;
        userId = user; label = value.getLabel(); details = value.getDetails(); occurredAt = now;
    }
    public String getDetails() { return details; }
    public BeneficiaryChange snapshot(BeneficiaryDetails value) { return new BeneficiaryChange(id, revision, operation, userId, label, value, occurredAt); }
}
