package ua.obs.payment.domain;
import java.util.UUID;
/** Payments of one company that wait for people: READY for signatures, AUTHORIZED for sending, UNDER_REVIEW for the bank's security check. */
public record CompanyPayments(UUID companyId, String name, long ready, long authorized, long underReview) {}
