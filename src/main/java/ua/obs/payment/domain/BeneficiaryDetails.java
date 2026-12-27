package ua.obs.payment.domain;

import java.util.List;

/** Requisites of a recipient, in the same shape a payment uses. The type is DOMESTIC or SWIFT. */
public record BeneficiaryDetails(PaymentType type, Party beneficiary, BeneficiaryBank swift) {

    /** Requisites are copied from invoices with spaces and lower-case letters. */
    public BeneficiaryDetails normalized() {
        if (beneficiary == null) return this;
        var p = beneficiary;
        var party = new Party(code(p.account()), text(p.name()), text(p.taxId()), text(p.bankCode()), text(p.bankName()), code(p.country()),
                text(p.address()), code(p.type()), text(p.identificationScheme()), p.structuredAddress());
        var bank = swift == null ? null : new BeneficiaryBank(code(swift.beneficiaryBic()), text(swift.beneficiaryBankAddress()), swift.correspondents());
        return new BeneficiaryDetails(type, party, bank);
    }
    /** The same rules a complete payment to this recipient has to pass. */
    public List<ValidationIssue> validate() {
        if (type != PaymentType.DOMESTIC && type != PaymentType.SWIFT) return List.of(new ValidationIssue("type", type == null ? "REQUIRED" : "DOMESTIC_OR_SWIFT_REQUIRED"));
        boolean international = type == PaymentType.SWIFT;
        var bank = swift == null ? null : new SwiftDetails(swift.beneficiaryBic(), swift.beneficiaryBankAddress(), null, null, null, swift.correspondents());
        var probe = new PaymentData(type, null, null, null, null, null, null, international ? "USD" : "UAH", null, beneficiary, List.of(), null, null, bank);
        return PaymentRules.validate(probe, true).stream().filter(issue -> issue.field().startsWith("beneficiary") || issue.field().equals("swift")
                || issue.field().startsWith("swift.beneficiary") || issue.field().startsWith("swift.correspondents")).toList();
    }
    /** Null for payments that have no outside recipient. */
    public static BeneficiaryDetails of(PaymentData data) {
        if (data.type() == null || data.type() == PaymentType.INTERNAL || data.destinationAccountId() != null
                || data.beneficiary() == null || data.beneficiary().account() == null) return null;
        if (data.type() != PaymentType.SWIFT) return new BeneficiaryDetails(PaymentType.DOMESTIC, data.beneficiary(), null);
        return data.swift() == null ? null : new BeneficiaryDetails(PaymentType.SWIFT, data.beneficiary(),
                new BeneficiaryBank(data.swift().beneficiaryBic(), data.swift().beneficiaryBankAddress(), data.swift().correspondents()));
    }
    public String bic() { return swift == null || swift.beneficiaryBic() == null ? "" : swift.beneficiaryBic(); }
    public String taxId() { return beneficiary.taxId() == null ? "" : beneficiary.taxId(); }

    private static String text(String value) { return value == null || value.isBlank() ? null : value.strip(); }
    private static String code(String value) { return text(value) == null ? null : value.replaceAll("\\s", "").toUpperCase(java.util.Locale.ROOT); }
}
