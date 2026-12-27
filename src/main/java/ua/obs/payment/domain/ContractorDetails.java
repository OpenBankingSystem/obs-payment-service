package ua.obs.payment.domain;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** A sole proprietor (ФОП) and one contract. Without vatRatePercent the contractor does not charge VAT. */
public record ContractorDetails(String name, String taxId, String iban, String bankName, String contractNumber, LocalDate contractDate,
        String service, Long defaultAmountMinor, Integer vatRatePercent) {
    private static final int[] WEIGHTS = {-1, 5, 7, 9, 4, 6, 10, 5, 7};

    public ContractorDetails normalized() {
        return new ContractorDetails(strip(name), strip(taxId), iban == null ? null : iban.replaceAll("\\s", "").toUpperCase(Locale.ROOT), strip(bankName),
                strip(contractNumber), contractDate, strip(service), defaultAmountMinor, vatRatePercent != null && vatRatePercent == 0 ? null : vatRatePercent);
    }
    public List<ValidationIssue> validate() {
        var issues = new ArrayList<ValidationIssue>();
        text(issues, "name", name, 140); text(issues, "bankName", bankName, 140); text(issues, "contractNumber", contractNumber, 50); text(issues, "service", service, 200);
        if (taxId == null) issues.add(new ValidationIssue("taxId", "REQUIRED"));
        else if (!validTaxId(taxId)) issues.add(new ValidationIssue("taxId", "INVALID_TAX_ID"));
        if (iban == null) issues.add(new ValidationIssue("iban", "REQUIRED"));
        else if (!UkrainianIban.isValid(iban)) issues.add(new ValidationIssue("iban", "INVALID_UA_IBAN"));
        if (contractDate == null) issues.add(new ValidationIssue("contractDate", "REQUIRED"));
        if (defaultAmountMinor != null && defaultAmountMinor <= 0) issues.add(new ValidationIssue("defaultAmountMinor", "MUST_BE_POSITIVE"));
        if (vatRatePercent != null && (vatRatePercent < 1 || vatRatePercent > 100)) issues.add(new ValidationIssue("vatRatePercent", "INVALID_VAT_RATE"));
        return List.copyOf(issues);
    }
    /** Ten digits of a person's number, the last one is a check digit. A company's code has eight and is not a sole proprietor. */
    public static boolean validTaxId(String value) {
        if (value == null || !value.matches("[0-9]{10}")) return false;
        int sum = 0;
        for (int i = 0; i < WEIGHTS.length; i++) sum += WEIGHTS[i] * (value.charAt(i) - '0');
        return Math.floorMod(sum, 11) % 10 == value.charAt(9) - '0';
    }
    static void text(List<ValidationIssue> issues, String field, String value, int maximum) {
        if (value == null || value.isBlank()) issues.add(new ValidationIssue(field, "REQUIRED"));
        else if (value.length() > maximum) issues.add(new ValidationIssue(field, "TOO_LONG"));
        else if (value.codePoints().anyMatch(Character::isISOControl)) issues.add(new ValidationIssue(field, "CONTROL_CHARACTER"));
    }
    private static String strip(String value) { return value == null || value.isBlank() ? null : value.strip(); }
}
