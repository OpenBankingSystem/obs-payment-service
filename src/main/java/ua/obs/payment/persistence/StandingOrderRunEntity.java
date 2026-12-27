package ua.obs.payment.persistence;
import jakarta.persistence.*;
import java.time.*;
import java.util.UUID;
@Entity @Table(name = "standing_order_runs", schema = "payment")
public class StandingOrderRunEntity implements org.springframework.data.domain.Persistable<UUID> {
    @Id @Column(name = "payment_id") private UUID paymentId;
    @Column(name = "order_id", nullable = false) private UUID orderId;
    @Column(nullable = false) private int number;
    @Column(name = "nominal_date", nullable = false) private LocalDate nominalDate;
    @Column(nullable = false, length = 16) private String state;
    @Column(name = "next_attempt_at", nullable = false) private Instant nextAttemptAt;
    @Column(name = "last_code", length = 64) private String lastCode;
    @Transient private boolean created;
    protected StandingOrderRunEntity() { }
    public StandingOrderRunEntity(UUID paymentId, UUID orderId, int number, LocalDate nominalDate, Instant now) {
        this.paymentId = paymentId; this.orderId = orderId; this.number = number; this.nominalDate = nominalDate; state = "PENDING"; nextAttemptAt = now; created = true;
    }
    @Override public UUID getId() { return paymentId; }
    @Override public boolean isNew() { return created; }
    public UUID getOrderId() { return orderId; }
    public int getNumber() { return number; }
    public LocalDate getNominalDate() { return nominalDate; }
    public String getLastCode() { return lastCode; }
    public boolean isPending() { return state.equals("PENDING"); }
    public void postpone(Instant until, String code) { nextAttemptAt = until; lastCode = code; }
    public void done(String code) { state = "DONE"; lastCode = code; }
}
