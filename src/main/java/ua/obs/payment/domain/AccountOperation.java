package ua.obs.payment.domain;

import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

/** A bank-posted movement, independently of payment instruction state. */
public record AccountOperation(UUID id, UUID clientId, UUID accountId, String bankOperationId,
        OperationDirection direction, long amountMinor, String currency, Instant occurredAt,
        String counterpartyIban, String counterpartyName, String purpose, UUID paymentId, Instant recordedAt,
        LocalDate bookingDate, LocalDate valueDate, String counterpartyTaxId, String documentNumber) { }
