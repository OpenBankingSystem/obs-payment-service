package ua.obs.payment.domain;
import java.util.List;
public record BeneficiaryPage(List<Beneficiary> items, int page, int size, boolean hasNext) {}
