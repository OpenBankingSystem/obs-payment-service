package ua.obs.payment.web;
import ua.obs.payment.domain.ContractorDetails;
/** expectedRevision is needed only to replace a contractor. */
public record ContractorRequest(Long expectedRevision, ContractorDetails details) {}
