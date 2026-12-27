package ua.obs.payment.domain;
import java.time.Instant;
import java.util.UUID;
public record PaymentSnapshot(UUID id, UUID clientId, UUID createdBy, PaymentData data,
        PaymentState state, long revision, String contentHash, String authorizationReference,
        String bankPaymentId, String failureCode, Instant createdAt, Instant updatedAt, UUID uetr) {
    public PaymentSnapshot(UUID id, UUID clientId, UUID createdBy, PaymentData data, PaymentState state, long revision,
            String contentHash, String authorizationReference, String bankPaymentId, String failureCode, Instant createdAt, Instant updatedAt) {
        this(id, clientId, createdBy, data, state, revision, contentHash, authorizationReference, bankPaymentId, failureCode, createdAt, updatedAt, null);
    }
}
