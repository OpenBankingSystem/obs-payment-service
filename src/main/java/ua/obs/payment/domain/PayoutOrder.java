package ua.obs.payment.domain;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/** One payment per act. Payments are numbered numberPrefix-1, numberPrefix-2 and so on. */
public record PayoutOrder(String name, UUID sourceAccountId, LocalDate documentDate, String numberPrefix, List<Item> items) {
    /** Without an amount the contract's default is paid; without a purpose it is written from the contract and the act. */
    public record Item(UUID contractorId, Long amountMinor, String actNumber, LocalDate actDate, String purpose) {}
    public PayoutOrder { items = items == null ? List.of() : java.util.Collections.unmodifiableList(new java.util.ArrayList<>(items)); }
}
