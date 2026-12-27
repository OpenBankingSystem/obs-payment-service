package ua.obs.payment.domain;
/** newRecipients counts accounts to which the company has never had an executed payment: security checks look at them more closely. */
public record Payout(PaymentBatch batch, int newRecipients) {}
