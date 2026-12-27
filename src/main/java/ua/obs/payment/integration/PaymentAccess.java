package ua.obs.payment.integration;
import ua.obs.payment.domain.*;
public interface PaymentAccess {
    PaymentActor authenticate(String token, String workload);
    void require(PaymentActor actor, String feature, String action, String resourceId);
    /** Companies where the person is an active member now. */
    default java.util.List<PaymentCompany> companies(PaymentActor actor) { throw new PaymentProblem(503, "ACCESS_SERVICE_UNAVAILABLE"); }
    AccountCheck checkAccounts(PaymentActor actor, PaymentData data);
    /** Reads an authoritative account snapshot with the caller's current account access. */
    default PaymentAccount readAccount(PaymentActor actor, java.util.UUID accountId) {
        throw new PaymentProblem(503, "ACCOUNT_SERVICE_UNAVAILABLE");
    }
    /** Accounts the user may see, in every currency. */
    default java.util.List<PaymentAccount> accounts(PaymentActor actor) {
        throw new PaymentProblem(503, "ACCOUNT_SERVICE_UNAVAILABLE");
    }
    /** Checks a bank-imported operation against the account registry without a user token. */
    default void requireOperationAccount(java.util.UUID clientId, java.util.UUID accountId, String currency) {
        throw new PaymentProblem(503, "ACCOUNT_SERVICE_UNAVAILABLE");
    }
    /** For scheduled payments: the account still belongs to the company, is active and has this currency. 403 when it is not. */
    default void requireActiveAccount(java.util.UUID clientId, java.util.UUID accountId, String currency) {
        throw new PaymentProblem(503, "ACCOUNT_SERVICE_UNAVAILABLE");
    }
    /** Checks a machine-created draft source without inventing an end-user token. */
    default void requirePayrollSource(java.util.UUID clientId, java.util.UUID accountId) {
        throw new PaymentProblem(503, "ACCOUNT_SERVICE_UNAVAILABLE");
    }
}
