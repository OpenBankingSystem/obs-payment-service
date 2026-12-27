package ua.obs.payment.domain;

import java.util.UUID;

/** Immutable source reference and payment content are included in the idempotency fingerprint. */
public record PayrollDraftCommand(UUID projectId, UUID runId, UUID lineId, PayrollPaymentKind kind, PaymentData data) { }
