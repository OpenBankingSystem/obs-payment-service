package ua.obs.payment.persistence;

import jakarta.persistence.*;
import org.hibernate.annotations.ColumnDefault;
import org.hibernate.annotations.Generated;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import ua.obs.payment.domain.*;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "payments", schema = "payment")
public class PaymentEntity {
    @Id @Generated @ColumnDefault("uuidv7()") @Column(name = "payment_id") private UUID id;
    @Column(name = "client_id", nullable = false) private UUID clientId;
    @Column(name = "created_by", nullable = false) private UUID createdBy;
    @JdbcTypeCode(SqlTypes.JSON) @Column(name = "instruction", nullable = false, columnDefinition = "jsonb") private String instruction;
    @Enumerated(EnumType.STRING) @Column(nullable = false, length = 16) private PaymentState state;
    @Version @Column(nullable = false) private long revision = 1;
    @Column(name = "content_hash", nullable = false, length = 64) private String contentHash;
    @Column(name = "authorization_reference", length = 255) private String authorizationReference;
    @Column(name = "bank_payment_id", length = 255) private String bankPaymentId;
    @Column(name = "failure_code", length = 64) private String failureCode;
    @Column(name = "uetr") private UUID uetr;
    @Column(name = "created_at", nullable = false) private Instant createdAt;
    @Column(name = "updated_at", nullable = false) private Instant updatedAt;

    protected PaymentEntity() { }
    public PaymentEntity(UUID clientId, UUID createdBy, String instruction, String hash, Instant now) {
        this.clientId = clientId; this.createdBy = createdBy; this.instruction = instruction;
        this.contentHash = hash; state = PaymentState.DRAFT; createdAt = now; updatedAt = now;
    }
    public UUID getId() { return id; }
    public UUID getClientId() { return clientId; }
    public UUID getCreatedBy() { return createdBy; }
    public PaymentState getState() { return state; }
    public long getRevision() { return revision; }
    public String getInstruction() { return instruction; }
    public String getContentHash() { return contentHash; }
    public String getAuthorizationReference() { return authorizationReference; }
    public String getFailureCode() { return failureCode; }
    public String getBankPaymentId() { return bankPaymentId; }
    public UUID getUetr() { return uetr; }
    public void assignUetr(UUID uetr) { this.uetr = uetr; }
    public void replace(String instruction, String hash, Instant now) { this.instruction = instruction; contentHash = hash; updatedAt = now; }
    public void transition(PaymentState next, Instant now) { state = next; updatedAt = now; failureCode = null; }
    public void authorize(String reference, Instant now) { authorizationReference = reference; transition(PaymentState.AUTHORIZED, now); }
    public void sent(String bankId, Instant now) { bankPaymentId = bankId; transition(PaymentState.IN_BANK, now); }
    public void unknown(Instant now) { transition(PaymentState.OUTCOME_UNKNOWN, now); }
    /** The only failure after which the same payment may be sent again: the bank certainly did not take it. */
    public boolean sendingExhausted() { return state == PaymentState.FAILED && "DISPATCH_ATTEMPTS_EXHAUSTED".equals(failureCode); }
    public void reject(Instant now) { transition(PaymentState.REJECTED, now); failureCode = "BANK_REJECTED"; }
    public void decline(String code, Instant now) { transition(PaymentState.REJECTED, now); failureCode = code; }
    public void fail(String code, Instant now) { transition(PaymentState.FAILED, now); failureCode = code; }
    public PaymentSnapshot snapshot(PaymentData data) { return new PaymentSnapshot(id, clientId, createdBy, data, state, revision,
        contentHash, authorizationReference, bankPaymentId, failureCode, createdAt, updatedAt, uetr); }
}
