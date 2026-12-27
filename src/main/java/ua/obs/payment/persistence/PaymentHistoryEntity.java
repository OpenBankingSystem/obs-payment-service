package ua.obs.payment.persistence;
import jakarta.persistence.*;
import org.hibernate.annotations.ColumnDefault;
import org.hibernate.annotations.Generated;
import ua.obs.payment.domain.*;
import java.time.Instant;
import java.util.UUID;
@Entity @Table(name = "payment_history", schema = "payment")
public class PaymentHistoryEntity {
    @Id @Generated @ColumnDefault("uuidv7()") @Column(name = "event_id") private UUID id;
    @Column(name = "payment_id", nullable = false) private UUID paymentId;
    @Column(name = "client_id", nullable = false) private UUID clientId;
    @Enumerated(EnumType.STRING) @Column(name = "from_state", length = 16) private PaymentState fromState;
    @Enumerated(EnumType.STRING) @Column(name = "to_state", nullable = false, length = 16) private PaymentState toState;
    @Column(nullable = false) private long revision;
    @Column(nullable = false, length = 32) private String operation;
    @Column(nullable = false, length = 512) private String caller;
    @Column(length = 64) private String code;
    @Column(name = "occurred_at", nullable = false) private Instant occurredAt;
    protected PaymentHistoryEntity() { }
    public PaymentHistoryEntity(PaymentEntity payment, PaymentState from, String operation, String caller, String code, Instant now) {
        paymentId = payment.getId(); clientId = payment.getClientId(); fromState = from; toState = payment.getState();
        revision = payment.getRevision(); this.operation = operation; this.caller = caller; this.code = code; occurredAt = now;
    }
    public PaymentHistory snapshot() { return new PaymentHistory(id, fromState, toState, revision, operation, caller, code, occurredAt); }
}
