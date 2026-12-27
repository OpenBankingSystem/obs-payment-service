package ua.obs.payment.application;
import ua.obs.payment.domain.PaymentSnapshot;
import java.util.UUID;
public record DispatchClaim(PaymentSnapshot payment, UUID leaseToken, UUID assessmentId, boolean reconciliationRequired) { }
