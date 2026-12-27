package ua.obs.payment.domain;

public record RegulatoryAssessment(String uahEquivalent, Boolean thresholdReached, Boolean currencySupervisionRequired, boolean referenceDataStub) {}
