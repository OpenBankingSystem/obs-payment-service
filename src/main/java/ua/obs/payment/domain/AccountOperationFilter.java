package ua.obs.payment.domain;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;

/** Inclusive calendar dates in the Ukrainian banking timezone. */
public record AccountOperationFilter(OperationDirection direction, LocalDate from, LocalDate to) {
    private static final ZoneId BANK_ZONE = ZoneId.of("Europe/Kyiv");

    public AccountOperationFilter {
        if (direction == null || (from != null && !validDate(from)) || (to != null && !validDate(to))
                || (from != null && to != null && from.isAfter(to)))
            throw new PaymentProblem(400, "INVALID_OPERATION_FILTER");
    }

    public Instant fromInclusive() { return from == null ? null : from.atStartOfDay(BANK_ZONE).toInstant(); }
    public Instant toExclusive() { return to == null ? null : to.plusDays(1).atStartOfDay(BANK_ZONE).toInstant(); }

    private static boolean validDate(LocalDate value) { return value.getYear() >= 1 && value.getYear() <= 9999; }
}
