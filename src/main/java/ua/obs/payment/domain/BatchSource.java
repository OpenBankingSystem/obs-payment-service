package ua.obs.payment.domain;
/** PAYOUT batches are created only together with their payout lines. */
public enum BatchSource { MANUAL, IMPORT, PAYOUT }
