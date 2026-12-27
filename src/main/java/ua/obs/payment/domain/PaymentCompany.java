package ua.obs.payment.domain;
/** One company of the person; the actor carries the profile they have there. */
public record PaymentCompany(PaymentActor actor, String name) {}
