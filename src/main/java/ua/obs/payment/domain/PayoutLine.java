package ua.obs.payment.domain;
import java.time.LocalDate;
import java.util.UUID;
/** reissuable: the money certainly did not leave and no other payment replaced this one yet. */
public record PayoutLine(int position, UUID paymentId, long revision, UUID contractorId, String contractorName, String documentNumber, Long amountMinor, String actNumber, LocalDate actDate,
        PaymentState state, String failureCode, UUID replaces, UUID replacedBy, boolean reissuable) {}
