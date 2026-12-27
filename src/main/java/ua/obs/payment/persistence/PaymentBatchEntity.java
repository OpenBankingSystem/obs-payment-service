package ua.obs.payment.persistence;
import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;
import org.hibernate.annotations.*;
import org.hibernate.type.SqlTypes;
import ua.obs.payment.domain.BatchSource;
@Entity @Table(name = "payment_batches", schema = "payment")
public class PaymentBatchEntity {
    @Id @Generated @ColumnDefault("uuidv7()") @Column(name = "batch_id") private UUID id;
    @Column(name = "client_id", nullable = false) private UUID clientId;
    @Column(nullable = false, length = 140) private String name;
    @Enumerated(EnumType.STRING) @Column(nullable = false, length = 16) private BatchSource source;
    @Column(name = "created_by", nullable = false) private UUID createdBy;
    @Column(name = "created_at", nullable = false) private Instant createdAt;
    @Column(name = "request_key", nullable = false, length = 128) private String requestKey;
    @Column(nullable = false, length = 64) private String fingerprint;
    @JdbcTypeCode(SqlTypes.JSON) @Column(columnDefinition = "jsonb") private String report;
    protected PaymentBatchEntity() { }
    public PaymentBatchEntity(UUID clientId, UUID user, String name, BatchSource source, String key, String fingerprint, String report, Instant now) {
        this.clientId = clientId; createdBy = user; this.name = name; this.source = source; requestKey = key; this.fingerprint = fingerprint; this.report = report; createdAt = now;
    }
    public UUID getId() { return id; }
    public String getName() { return name; }
    public BatchSource getSource() { return source; }
    public UUID getCreatedBy() { return createdBy; }
    public Instant getCreatedAt() { return createdAt; }
    public String getFingerprint() { return fingerprint; }
    public String getReport() { return report; }
    public void report(String value) { report = value; }
}
