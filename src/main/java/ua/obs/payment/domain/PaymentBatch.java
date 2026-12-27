package ua.obs.payment.domain;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
public record PaymentBatch(UUID id, String name, BatchSource source, UUID createdBy, Instant createdAt, List<BatchTotal> totals) {}
