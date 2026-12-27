package ua.obs.payment.domain;

import java.time.Instant;
import java.util.UUID;

public record SwiftTrackingCommand(UUID clientId, UUID paymentId, UUID uetr, String eventId, SwiftTrackingStatus status,
        String reasonCode, String agentBic, String nextAgentBic, Long amountMinor, String currency,
        Long feeMinor, String feeCurrency, Instant reportedAt) { }
