package ua.obs.payment.integration;
public record BankResult(boolean accepted, String bankPaymentId, String code, boolean retryable, java.util.UUID uetr) {
    public BankResult(boolean accepted, String bankPaymentId, String code, boolean retryable) { this(accepted, bankPaymentId, code, retryable, null); }
    public static BankResult retry(String code) { return new BankResult(false, null, code, true); }
}
