package ua.obs.payment.persistence;
import jakarta.persistence.*;
import org.hibernate.annotations.*;
import org.hibernate.type.SqlTypes;
import java.time.Instant;
import java.util.UUID;
@Entity @Table(name = "idempotency", schema = "payment", uniqueConstraints = @UniqueConstraint(columnNames = {"client_id", "principal", "request_key"}))
public class IdempotencyEntity {
    @Id @Generated @ColumnDefault("uuidv7()") @Column(name = "idempotency_id") private UUID id;
    @Column(name = "client_id", nullable = false) private UUID clientId;
    @Column(nullable = false, length = 255) private String principal;
    @Column(name = "request_key", nullable = false, length = 128) private String requestKey;
    @Column(nullable = false, length = 64) private String fingerprint;
    @JdbcTypeCode(SqlTypes.JSON) @Column(nullable = false, columnDefinition = "jsonb") private String response;
    @Column(name = "created_at", nullable = false) private Instant createdAt;
    protected IdempotencyEntity() { }
    public IdempotencyEntity(UUID clientId, String principal, String key, String fingerprint, String response, Instant now) {
        this.clientId = clientId; this.principal = principal; requestKey = key; this.fingerprint = fingerprint; this.response = response; createdAt = now;
    }
    public String getFingerprint() { return fingerprint; }
    public String getResponse() { return response; }
}
