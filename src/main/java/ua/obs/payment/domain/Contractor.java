package ua.obs.payment.domain;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
/** requisitesChanged* tell who last replaced the account or tax number; warnings come only with a change. */
public record Contractor(UUID id, ContractorDetails details, long revision, UUID createdBy, Instant createdAt, UUID updatedBy, Instant updatedAt,
        UUID requisitesChangedBy, Instant requisitesChangedAt, List<ValidationIssue> warnings) {}
