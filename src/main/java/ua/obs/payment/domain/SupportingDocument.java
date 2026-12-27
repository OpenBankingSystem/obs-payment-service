package ua.obs.payment.domain;

public record SupportingDocument(String type, java.util.UUID documentId, String sha256) {}
