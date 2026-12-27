package ua.obs.payment.integration;
public record AccountCheck(boolean allowed, String code, long accountRevision, long policyRevision) {}
