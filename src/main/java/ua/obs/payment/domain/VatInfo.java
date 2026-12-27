package ua.obs.payment.domain;

public record VatInfo(String treatment, Integer ratePercent, Long amountMinor) {}
