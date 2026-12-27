package ua.obs.payment.domain;
public record Party(String account, String name, String taxId, String bankCode, String bankName,
                    String country, String address, String type, String identificationScheme, PartyAddress structuredAddress) {
    public Party(String account, String name, String taxId, String bankCode, String bankName, String country, String address) {
        this(account, name, taxId, bankCode, bankName, country, address, null, null, null);
    }
}
