package ua.obs.payment.persistence;
import jakarta.persistence.*;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.hibernate.annotations.*;
import org.hibernate.type.SqlTypes;
import ua.obs.payment.domain.*;
@Entity @Table(name = "beneficiaries", schema = "payment")
public class BeneficiaryEntity {
    @Id @Generated @ColumnDefault("uuidv7()") @Column(name = "beneficiary_id") private UUID id;
    @Column(name = "client_id", nullable = false) private UUID clientId;
    @Column(length = 140) private String label;
    @Enumerated(EnumType.STRING) @Column(nullable = false, length = 16) private PaymentType type;
    @Column(nullable = false, length = 34) private String account;
    @Column(nullable = false, length = 11) private String bic;
    @Column(name = "tax_id", nullable = false, length = 20) private String taxId;
    @JdbcTypeCode(SqlTypes.JSON) @Column(nullable = false, columnDefinition = "jsonb") private String details;
    @Column(name = "search_text", nullable = false, columnDefinition = "text") private String searchText;
    @Enumerated(EnumType.STRING) @Column(nullable = false, length = 16) private BeneficiarySource source;
    @Version @Column(nullable = false) private long revision = 1;
    @Column(name = "created_by", nullable = false) private UUID createdBy;
    @Column(name = "created_at", nullable = false) private Instant createdAt;
    @Column(name = "updated_by", nullable = false) private UUID updatedBy;
    @Column(name = "updated_at", nullable = false) private Instant updatedAt;
    @Column(name = "requisites_changed_by") private UUID requisitesChangedBy;
    @Column(name = "requisites_changed_at") private Instant requisitesChangedAt;
    @Column(name = "deleted_at") private Instant deletedAt;
    // Written only by BeneficiaryRepository: using an entry must not change its revision.
    @Column(name = "use_count", nullable = false, updatable = false) private long useCount;
    @Column(name = "last_used_at", updatable = false) private Instant lastUsedAt;
    protected BeneficiaryEntity() { }
    public BeneficiaryEntity(UUID clientId, UUID user, BeneficiarySource source, String label, BeneficiaryDetails value, String json, Instant now) {
        this.clientId = clientId; this.source = source; createdBy = user; createdAt = now; write(user, label, value, json, now);
    }
    public UUID getId() { return id; }
    public long getRevision() { return revision; }
    public String getLabel() { return label; }
    public String getDetails() { return details; }
    public void replace(UUID user, String label, BeneficiaryDetails value, String json, Instant now) {
        // Another account or bank under a familiar name is what a colleague has to notice.
        if (!account.equals(value.beneficiary().account()) || !bic.equals(value.bic())) { requisitesChangedBy = user; requisitesChangedAt = now; }
        write(user, label, value, json, now);
    }
    public void delete(UUID user, Instant now) { deletedAt = now; updatedBy = user; updatedAt = now; }
    private void write(UUID user, String label, BeneficiaryDetails value, String json, Instant now) {
        this.label = label; type = value.type(); account = value.beneficiary().account(); bic = value.bic(); taxId = value.taxId();
        details = json; searchText = searchText(label, value); updatedBy = user; updatedAt = now;
    }
    public static String searchText(String label, BeneficiaryDetails value) {
        return String.join("\n", label == null ? "" : label, value.beneficiary().name(), value.beneficiary().account(), value.taxId(), value.bic())
                .toLowerCase(java.util.Locale.ROOT);
    }
    public Beneficiary snapshot(BeneficiaryDetails value, List<ValidationIssue> warnings) {
        return new Beneficiary(id, label, value, source, revision, createdBy, createdAt, updatedBy, updatedAt, requisitesChangedBy, requisitesChangedAt,
                useCount, lastUsedAt, warnings);
    }
}
