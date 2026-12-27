package ua.obs.payment.integration;
import ua.obs.payment.domain.*;
public interface BankGateway {
    /**
     * Adapter must deduplicate paymentId permanently, including ambiguous failures and lease recovery.
     * The mandate is the signed standing order of a scheduled payment, null for a payment signed by itself.
     */
    BankResult send(PaymentSnapshot payment, StandingOrderMandate mandate);
    default BankResult send(PaymentSnapshot payment) { return send(payment, null); }
}
