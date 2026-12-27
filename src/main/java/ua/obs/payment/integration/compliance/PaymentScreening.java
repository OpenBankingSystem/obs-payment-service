package ua.obs.payment.integration.compliance;

import java.util.UUID;
import ua.obs.payment.domain.PaymentData;

/** Sanctions screening of a payment's parties right before it is sent to the bank. */
public interface PaymentScreening {
    /**
     * Returns when the payment may go on. Throws 409 PAYMENT_UNDER_REVIEW while an officer has to decide or the payment is
     * blocked: the customer must not learn which, or why. Throws 503 when nothing could be concluded.
     */
    void requireClear(UUID clientId, UUID paymentId, PaymentData data);
}
