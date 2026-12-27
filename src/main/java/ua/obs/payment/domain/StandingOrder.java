package ua.obs.payment.domain;
import java.time.*;
import java.util.UUID;
/** totalAmountMinor is the most this order can ever spend. pauseReason is set when the service itself stopped the order. */
public record StandingOrder(UUID id, UUID clientId, String name, StandingOrderData data, StandingOrderState state, long revision, String contentHash,
        int totalPayments, String totalAmountMinor, Integer nextNumber, LocalDate nextDate, String pauseReason,
        UUID createdBy, UUID activatedBy, Instant createdAt, Instant updatedAt) {}
