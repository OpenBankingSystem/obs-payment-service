package ua.obs.payment.domain;

import java.time.Instant;
import java.util.UUID;

/** One step reported by a bank. Amounts are minor units of their own currency. */
public record SwiftTrackingEvent(UUID id, SwiftTrackingStatus status, String reasonCode, String agentBic, String nextAgentBic,
        Long amountMinor, String currency, Long feeMinor, String feeCurrency, Instant reportedAt) { }
