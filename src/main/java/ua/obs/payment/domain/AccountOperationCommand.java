package ua.obs.payment.domain;

import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

public record AccountOperationCommand(UUID clientId, UUID accountId, String bankOperationId,
        OperationDirection direction, long amountMinor, String currency, Instant occurredAt,
        String counterpartyIban, String counterpartyName, String purpose, UUID paymentId,
        LocalDate bookingDate, LocalDate valueDate, String counterpartyTaxId, String documentNumber) { }
