package ua.obs.payment.domain;
public record Correspondent(String bic, String bankName, String account, String country, String address,
                            String clearingSystemCode, String clearingBankId) {}
