package ua.obs.payment.persistence;
import jakarta.persistence.*;
import java.math.BigInteger;
import java.time.*;
import java.util.UUID;
import org.hibernate.annotations.*;
import org.hibernate.type.SqlTypes;
import ua.obs.payment.domain.*;
@Entity @Table(name = "standing_orders", schema = "payment")
public class StandingOrderEntity {
    @Id @Generated @ColumnDefault("uuidv7()") @Column(name = "order_id") private UUID id;
    @Column(name = "client_id", nullable = false) private UUID clientId;
    @Column(nullable = false, length = 140) private String name;
    @JdbcTypeCode(SqlTypes.JSON) @Column(nullable = false, columnDefinition = "jsonb") private String instruction;
    @Column(name = "content_hash", nullable = false, length = 64) private String contentHash;
    @Enumerated(EnumType.STRING) @Column(nullable = false, length = 16) private StandingOrderState state;
    @Version @Column(nullable = false) private long revision = 1;
    @Column(name = "authorization_reference", length = 255) private String authorizationReference;
    @Column(name = "created_by", nullable = false) private UUID createdBy;
    @Column(name = "activated_by") private UUID activatedBy;
    @Column(name = "next_number") private Integer nextNumber;
    @Column(name = "next_date") private LocalDate nextDate;
    @Column(name = "pause_reason", length = 64) private String pauseReason;
    @Column(name = "request_key", nullable = false, length = 128) private String requestKey;
    @Column(name = "created_at", nullable = false) private Instant createdAt;
    @Column(name = "updated_at", nullable = false) private Instant updatedAt;
    protected StandingOrderEntity() { }
    public StandingOrderEntity(UUID clientId, UUID user, String key, String name, String instruction, String hash, Instant now) {
        this.clientId = clientId; createdBy = user; requestKey = key; createdAt = now; state = StandingOrderState.DRAFT; replace(name, instruction, hash, now);
    }
    public UUID getId() { return id; }
    public UUID getClientId() { return clientId; }
    public String getName() { return name; }
    public String getInstruction() { return instruction; }
    public String getContentHash() { return contentHash; }
    public StandingOrderState getState() { return state; }
    public long getRevision() { return revision; }
    public String getAuthorizationReference() { return authorizationReference; }
    public UUID getActivatedBy() { return activatedBy; }
    public Integer getNextNumber() { return nextNumber; }
    public LocalDate getNextDate() { return nextDate; }
    public void replace(String name, String instruction, String hash, Instant now) { this.name = name; this.instruction = instruction; contentHash = hash; updatedAt = now; }
    public void transition(StandingOrderState next, Instant now) {
        state = next; updatedAt = now; pauseReason = null;
        if (next != StandingOrderState.ACTIVE) { nextNumber = null; nextDate = null; }
    }
    public void authorize(String reference, Instant now) { authorizationReference = reference; transition(StandingOrderState.AUTHORIZED, now); }
    public void activate(UUID user, int number, LocalDate date, Instant now) { transition(StandingOrderState.ACTIVE, now); activatedBy = user; schedule(number, date, now); }
    public void schedule(int number, LocalDate date, Instant now) { nextNumber = number; nextDate = date; updatedAt = now; }
    public void stop(String reason, Instant now) { transition(StandingOrderState.PAUSED, now); pauseReason = reason; }
    public StandingOrder snapshot(StandingOrderData data) {
        // A draft may still have no complete schedule or amount.
        boolean complete = data.validate().isEmpty(); int count = complete ? data.schedule().count() : 0;
        String total = complete ? BigInteger.valueOf(data.payment().amountMinor()).multiply(BigInteger.valueOf(count)).toString() : null;
        return new StandingOrder(id, clientId, name, data, state, revision, contentHash, count, total, nextNumber, nextDate, pauseReason, createdBy, activatedBy, createdAt, updatedAt);
    }
}
