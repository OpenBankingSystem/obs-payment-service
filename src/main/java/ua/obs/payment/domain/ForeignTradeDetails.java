package ua.obs.payment.domain;

public record ForeignTradeDetails(String contractNumber, java.time.LocalDate contractDate, String contractCurrency, String invoiceNumber, java.time.LocalDate invoiceDate) {}
