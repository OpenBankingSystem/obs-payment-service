package ua.obs.payment.domain;
public record TaxInfo(String code, String additionalInfo, Long amountMinor, String notification,
                      String taxType, String account, String budgetCode) {
    public TaxInfo(String code, String additionalInfo) { this(code, additionalInfo, null, null, null, null, null); }
}
