package ua.obs.payment.domain;
public enum PaymentState { DRAFT, READY, AUTHORIZED, QUEUED, SENDING, IN_BANK, EXECUTED, REJECTED, FAILED, CANCELLED, UNDER_REVIEW,
    /** The bank may have taken the payment and its answer was lost. Never treat it as failed or pay it again. */
    OUTCOME_UNKNOWN }
