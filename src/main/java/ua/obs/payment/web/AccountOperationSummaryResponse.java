package ua.obs.payment.web;

import java.util.UUID;
import ua.obs.payment.domain.AccountOperationSummary;
import ua.obs.payment.domain.OperationDirection;

/** Decimal strings retain exact totals in browser clients beyond JavaScript's integer range. */
public record AccountOperationSummaryResponse(UUID accountId, String currency, OperationDirection direction,
        long incomingCount, long outgoingCount, long totalCount, String incomingMinor,
        String outgoingMinor, String totalMinor, String netMinor) {
    public static AccountOperationSummaryResponse from(AccountOperationSummary value) {
        return new AccountOperationSummaryResponse(value.accountId(), value.currency(), value.direction(), value.incomingCount(),
                value.outgoingCount(), value.totalCount(), value.incomingMinor().toString(),
                value.outgoingMinor().toString(), value.totalMinor().toString(), value.netMinor().toString());
    }
}
