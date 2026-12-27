package ua.obs.payment.integration;

import java.util.UUID;

/** Bank account data needed by payments; an absent balance differs from a known zero balance. */
public record PaymentAccount(UUID id, String iban, String name, String currency, Long balanceMinor) {}
