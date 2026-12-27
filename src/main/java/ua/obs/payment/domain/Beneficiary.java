package ua.obs.payment.domain;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
/** requisitesChanged*: who last replaced the account or the bank. Show it before paying: a swapped account is a common fraud. */
public record Beneficiary(UUID id, String label, BeneficiaryDetails details, BeneficiarySource source, long revision,
        UUID createdBy, Instant createdAt, UUID updatedBy, Instant updatedAt, UUID requisitesChangedBy, Instant requisitesChangedAt,
        long useCount, Instant lastUsedAt, List<ValidationIssue> warnings) {
    public Beneficiary { warnings = warnings == null ? List.of() : List.copyOf(warnings); }
}
