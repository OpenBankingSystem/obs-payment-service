package ua.obs.payment.domain;

/** Explicit form fields; VAT amount is part of the signed instruction, in kopecks. */
public record DomesticDetails(PaymentCategory category, TransferPriority transferPriority, String currencyCode,
                              Boolean vatIncluded, Integer vatRatePercent, Long vatAmountMinor) {}
