package ua.obs.payment.domain;

import java.math.BigInteger;
import java.util.UUID;

/** Gross total and signed net movement use arbitrary precision minor units. */
public record AccountOperationSummary(UUID accountId, String currency, OperationDirection direction,
        long incomingCount, long outgoingCount, long totalCount, BigInteger incomingMinor,
        BigInteger outgoingMinor, BigInteger totalMinor, BigInteger netMinor) { }
