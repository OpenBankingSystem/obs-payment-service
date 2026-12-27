package ua.obs.payment.web;
import ua.obs.payment.domain.BeneficiaryDetails;
public record ReplaceBeneficiaryRequest(long expectedRevision, String label, BeneficiaryDetails details) {}
