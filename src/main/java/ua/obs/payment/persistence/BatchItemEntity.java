package ua.obs.payment.persistence;
import jakarta.persistence.*;
import java.util.UUID;
@Entity @Table(name = "batch_items", schema = "payment")
public class BatchItemEntity implements org.springframework.data.domain.Persistable<UUID> {
    @Id @Column(name = "payment_id") private UUID paymentId;
    @Column(name = "batch_id", nullable = false) private UUID batchId;
    @Column(name = "client_id", nullable = false) private UUID clientId;
    @Column(nullable = false) private int position;
    @Transient private boolean created;
    protected BatchItemEntity() { }
    public BatchItemEntity(UUID paymentId, UUID batchId, UUID clientId, int position) { this.paymentId = paymentId; this.batchId = batchId; this.clientId = clientId; this.position = position; created = true; }
    @Override public UUID getId() { return paymentId; }
    @Override public boolean isNew() { return created; }
    public int getPosition() { return position; }
}
