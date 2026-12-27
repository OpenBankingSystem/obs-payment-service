package ua.obs.payment.domain;

/** Allows bounded public reason codes without exposing dependency error details. */
public final class PaymentErrorCodes {
    private PaymentErrorCodes() { }

    public static String safeCode(String value, String fallback) {
        return value != null && value.matches("[A-Z0-9_.:-]{1,64}") ? value : fallback;
    }
}
