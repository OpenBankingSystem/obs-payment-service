package ua.obs.payment.persistence;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.hibernate.annotations.ColumnDefault;
import org.hibernate.annotations.Generated;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import ua.obs.payment.domain.*;

@Entity @Table(name = "contractors", schema = "payment")
public class ContractorEntity {
    @Id @Generated @ColumnDefault("uuidv7()") @Column(name = "contractor_id") private UUID id;
    @Column(name = "client_id", nullable = false) private UUID clientId;
    @Column(name = "tax_id", nullable = false, length = 10) private String taxId;
    @Column(name = "contract_number", nullable = false, length = 50) private String contractNumber;
    @JdbcTypeCode(SqlTypes.JSON) @Column(nullable = false, columnDefinition = "jsonb") private String details;
    @Column(name = "search_text", nullable = false, columnDefinition = "text") private String searchText;
    @Version @Column(nullable = false) private long revision = 1;
    @Column(name = "created_by", nullable = false) private UUID createdBy;
    @Column(name = "created_at", nullable = false) private Instant createdAt;
    @Column(name = "updated_by", nullable = false) private UUID updatedBy;
    @Column(name = "updated_at", nullable = false) private Instant updatedAt;
    @Column(name = "requisites_changed_by") private UUID requisitesChangedBy;
    @Column(name = "requisites_changed_at") private Instant requisitesChangedAt;
    @Column(name = "deleted_at") private Instant deletedAt;
    protected ContractorEntity() { }
    public ContractorEntity(UUID clientId, UUID user, ContractorDetails value, String json, Instant now) {
        this.clientId = clientId; createdBy = user; createdAt = now; write(user, value, json, now);
    }
    public UUID getId() { return id; }
    public long getRevision() { return revision; }
    public String getTaxId() { return taxId; }
    public String getContractNumber() { return contractNumber; }
    public String getDetails() { return details; }
    public void replace(UUID user, ContractorDetails before, ContractorDetails value, String json, Instant now) {
        // A new account under a familiar name is the classic invoice fraud, so colleagues must see it.
        if (!before.iban().equals(value.iban()) || !before.taxId().equals(value.taxId())) { requisitesChangedBy = user; requisitesChangedAt = now; }
        write(user, value, json, now);
    }
    public void delete(UUID user, Instant now) { deletedAt = now; updatedBy = user; updatedAt = now; }
    private void write(UUID user, ContractorDetails value, String json, Instant now) {
        taxId = value.taxId(); contractNumber = value.contractNumber(); details = json; updatedBy = user; updatedAt = now;
        searchText = String.join("\n", value.name(), value.taxId(), value.iban(), value.contractNumber()).toLowerCase(Locale.ROOT);
    }
    public Contractor snapshot(ContractorDetails value, List<ValidationIssue> warnings) {
        return new Contractor(id, value, revision, createdBy, createdAt, updatedBy, updatedAt, requisitesChangedBy, requisitesChangedAt, warnings);
    }
}
