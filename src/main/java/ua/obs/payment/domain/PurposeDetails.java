package ua.obs.payment.domain;

public record PurposeDetails(String description, String primaryDocumentNumber, java.time.LocalDate primaryDocumentDate, VatInfo vat) {}
