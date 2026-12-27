package ua.obs.payment.web;
import ua.obs.payment.domain.BeneficiaryDetails;
public record BeneficiaryRequest(String label, BeneficiaryDetails details) {}
