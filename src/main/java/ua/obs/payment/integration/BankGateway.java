package ua.obs.payment.integration;
import ua.obs.payment.domain.*;
public interface BankGateway {
    BankLookup lookup(PaymentSnapshot payment);
    interface Prepared { BankResult submit(); }
    /**
     * Adapter must deduplicate paymentId permanently, including ambiguous failures and lease recovery.
     * The mandate is the signed standing order of a scheduled payment, null for a payment signed by itself.
     */
    Prepared prepare(PaymentSnapshot payment, StandingOrderMandate mandate);
    default BankResult send(PaymentSnapshot payment, StandingOrderMandate mandate) {
        try { return prepare(payment, mandate).submit(); }
        catch (PaymentProblem problem) {
            return problem.httpStatus() >= 500 ? BankResult.retry(problem.code()) : new BankResult(false, null, problem.code(), false);
        }
    }
    default BankResult send(PaymentSnapshot payment) { return send(payment, null); }
}
