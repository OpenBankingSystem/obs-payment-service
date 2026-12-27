package ua.obs.payment.domain;
/** amountMinor is text: a sum may exceed what a JSON number keeps exactly. */
public record BatchTotal(PaymentState state, String currency, long count, String amountMinor) {}
