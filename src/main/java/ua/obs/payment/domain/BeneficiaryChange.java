package ua.obs.payment.domain;
import java.time.Instant;
import java.util.UUID;
/** The directory entry as it was left by this change. */
public record BeneficiaryChange(UUID id, long revision, String operation, UUID userId, String label, BeneficiaryDetails details, Instant occurredAt) {}
