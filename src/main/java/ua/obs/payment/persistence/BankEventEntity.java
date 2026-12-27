package ua.obs.payment.persistence;
import jakarta.persistence.*;
import org.hibernate.annotations.ColumnDefault;
import org.hibernate.annotations.Generated;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import java.time.Instant;
import java.util.UUID;
@Entity @Table(name = "bank_events", schema = "payment", uniqueConstraints = @UniqueConstraint(columnNames = {"client_id", "event_key"}))
public class BankEventEntity {
    @Id @Generated @ColumnDefault("uuidv7()") @Column(name = "event_id") private UUID id;
    @Column(name = "client_id", nullable = false) private UUID clientId;
    @Column(name = "event_key", nullable = false, length = 128) private String eventKey;
    @Column(nullable = false, length = 64) private String fingerprint;
    @JdbcTypeCode(SqlTypes.JSON) @Column(nullable = false, columnDefinition = "jsonb") private String response;
    @Column(name = "created_at", nullable = false) private Instant createdAt;
    protected BankEventEntity() { }
    public BankEventEntity(UUID clientId, String key, String fingerprint, String response, Instant now) {
        this.clientId = clientId; eventKey = key; this.fingerprint = fingerprint; this.response = response; createdAt = now;
    }
    public String getFingerprint() { return fingerprint; }
    public String getResponse() { return response; }
}
