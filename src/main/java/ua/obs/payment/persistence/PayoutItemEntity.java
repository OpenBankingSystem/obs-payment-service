package ua.obs.payment.persistence;

import jakarta.persistence.*;
import java.time.LocalDate;
import java.util.UUID;

@Entity @Table(name = "payout_items", schema = "payment")
public class PayoutItemEntity implements org.springframework.data.domain.Persistable<UUID> {
    @Id @Column(name = "payment_id") private UUID paymentId;
    @Column(name = "batch_id", nullable = false) private UUID batchId;
    @Column(name = "client_id", nullable = false) private UUID clientId;
    @Column(nullable = false) private int position;
    @Column(name = "contractor_id", nullable = false) private UUID contractorId;
    @Column(name = "contractor_name", nullable = false, length = 140) private String contractorName;
    @Column(name = "act_number", nullable = false, length = 50) private String actNumber;
    @Column(name = "act_date", nullable = false) private LocalDate actDate;
    @Column(name = "replaces_payment_id") private UUID replaces;
    @Transient private boolean created;
    protected PayoutItemEntity() { }
    public PayoutItemEntity(UUID paymentId, UUID batchId, UUID clientId, int position, UUID contractorId, String contractorName, String actNumber, LocalDate actDate, UUID replaces) {
        this.paymentId = paymentId; this.batchId = batchId; this.clientId = clientId; this.position = position; this.contractorId = contractorId;
        this.contractorName = contractorName; this.actNumber = actNumber; this.actDate = actDate; this.replaces = replaces; created = true;
    }
    @Override public UUID getId() { return paymentId; }
    @Override public boolean isNew() { return created; }
    public UUID getBatchId() { return batchId; }
    public int getPosition() { return position; }
    public UUID getContractorId() { return contractorId; }
    public String getContractorName() { return contractorName; }
    public String getActNumber() { return actNumber; }
    public LocalDate getActDate() { return actDate; }
    public UUID getReplaces() { return replaces; }
}
