package ua.obs.payment.integration;

/** Only an explicit NOT_ACCEPTED permits a new submission. Absence or a timeout is inconclusive. */
public sealed interface BankLookup {
    enum Status implements BankLookup { UNKNOWN, NOT_ACCEPTED, REJECTED }
    record Accepted(String bankPaymentId, java.util.UUID uetr) implements BankLookup {}
}
