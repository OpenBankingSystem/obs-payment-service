package ua.obs.payment.domain;
import java.util.List;
public record ContractorPage(List<Contractor> contractors, int page, int size, boolean hasNext) {}
