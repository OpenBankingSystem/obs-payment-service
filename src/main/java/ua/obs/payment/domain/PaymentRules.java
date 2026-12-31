package ua.obs.payment.domain;

import java.util.ArrayList;
import java.util.Currency;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Pure instruction validation; authoritative ownership, account and limits checks belong to account service. */
public final class PaymentRules {
    private static final Set<String> COUNTRIES = Set.of(Locale.getISOCountries());
    /** Numeric codes that name exactly one currency; a few were shared by a currency and its predecessor. */
    private static final java.util.Map<String, String> ALPHABETIC = Currency.getAvailableCurrencies().stream()
            .filter(currency -> currency.getDefaultFractionDigits() >= 0)
            .collect(java.util.stream.Collectors.groupingBy(Currency::getNumericCodeAsString)).entrySet().stream()
            .filter(codes -> codes.getValue().size() == 1)
            .collect(java.util.stream.Collectors.toUnmodifiableMap(java.util.Map.Entry::getKey, codes -> codes.getValue().getFirst().getCurrencyCode()));
    private PaymentRules() { }

    public static List<ValidationIssue> validate(PaymentData data, boolean complete) {
        var issues = new ArrayList<ValidationIssue>();
        if (data == null) return List.of(new ValidationIssue("data", "REQUIRED"));
        required(issues, "type", data.type(), complete);
        required(issues, "sourceAccountId", data.sourceAccountId(), complete);
        text(issues, "documentNumber", data.documentNumber(), 35, complete);
        if (data.documentNumber() != null && !data.documentNumber().matches("[\\p{L}\\p{N}_-]{1,35}")) issue(issues, "documentNumber", "INVALID_FORMAT");
        required(issues, "documentDate", data.documentDate(), complete);
        required(issues, "valueDate", data.valueDate(), complete);
        if (data.documentDate() != null && data.valueDate() != null && data.valueDate().isBefore(data.documentDate())) issue(issues, "valueDate", "BEFORE_DOCUMENT_DATE");
        required(issues, "amountMinor", data.amountMinor(), complete);
        if (data.amountMinor() != null && data.amountMinor() <= 0) issue(issues, "amountMinor", "MUST_BE_POSITIVE");
        text(issues, "currency", data.currency(), 3, complete);
        if (data.currency() != null && !validCurrency(data.currency())) issue(issues, "currency", "INVALID_CURRENCY");
        text(issues, "purpose", data.purpose(), 420, complete);
        boolean national = "UAH".equals(data.currency()) || "980".equals(data.currency());
        if (data.type() != null && data.currency() != null) {
            if ((data.type() == PaymentType.DOMESTIC || data.type() == PaymentType.INSTANT) && !national) issue(issues, "currency", "NATIONAL_CURRENCY_REQUIRED");
            if ((data.type() == PaymentType.DOMESTIC_FX || data.type() == PaymentType.SWIFT) && national) issue(issues, "currency", "FOREIGN_CURRENCY_REQUIRED");
        }
        if (data.type() == PaymentType.INTERNAL) {
            required(issues, "destinationAccountId", data.destinationAccountId(), complete);
            if (data.sourceAccountId() != null && data.sourceAccountId().equals(data.destinationAccountId())) issue(issues, "destinationAccountId", "SAME_AS_SOURCE");
        } else if (data.destinationAccountId() != null) issue(issues, "destinationAccountId", "ONLY_INTERNAL_PAYMENT");
        boolean swift = data.type() == PaymentType.SWIFT;
        boolean domestic = data.type() == PaymentType.DOMESTIC || data.type() == PaymentType.INSTANT || data.type() == PaymentType.DOMESTIC_FX;
        if (data.beneficiary() != null) party(issues, "beneficiary", data.beneficiary(), complete && (swift || domestic), domestic, swift);
        else if (complete && (swift || domestic)) issue(issues, "beneficiary", "REQUIRED");
        if (data.type() == PaymentType.DOMESTIC_FX && data.beneficiary() != null && validUkrainianIban(data.beneficiary().account())
                && !data.beneficiary().account().substring(10).matches("0*(2600[0-9]+|2650[0-9]+|2610[0-9]+|2651[0-9]+|25[0-9]+|2603[0-9]+)"))
            issue(issues, "beneficiary.account", "UNSUPPORTED_DOMESTIC_FX_ACCOUNT");
        if (data.actualPayer() != null) party(issues, "actualPayer", data.actualPayer(), complete, false, false);
        if (data.actualBeneficiary() != null) party(issues, "actualBeneficiary", data.actualBeneficiary(), complete, false, false);
        if (!data.taxes().isEmpty() && data.type() != null && data.type() != PaymentType.DOMESTIC && data.type() != PaymentType.INSTANT) issue(issues, "taxes", "ONLY_NATIONAL_DOMESTIC_PAYMENT");
        if (data.taxes().size() > 20) issue(issues, "taxes", "TOO_MANY");
        for (int i = 0; i < data.taxes().size(); i++) {
            var tax = data.taxes().get(i);
            if (tax == null) { issue(issues, "taxes[" + i + "]", "REQUIRED"); continue; }
            var field = "taxes[" + i + "]";
            text(issues, field + ".code", tax.code(), 3, complete && !(data.domestic() != null && data.domestic().category() == PaymentCategory.BUDGET));
            if (tax.code() != null && !tax.code().matches("[0-9]{3}")) issue(issues, field + ".code", "INVALID_TAX_CODE");
            if (tax.amountMinor() != null && tax.amountMinor() < 0) issue(issues, field + ".amountMinor", "MUST_NOT_BE_NEGATIVE");
            if (tax.amountMinor() != null && data.amountMinor() != null && tax.amountMinor() > data.amountMinor()) issue(issues, field + ".amountMinor", "EXCEEDS_PAYMENT_AMOUNT");
            text(issues, field + ".notification", tax.notification(), 140, false);
            text(issues, field + ".taxType", tax.taxType(), 35, false);
            text(issues, field + ".account", tax.account(), 29, false);
            if (tax.account() != null && !validUkrainianIban(tax.account())) issue(issues, field + ".account", "INVALID_UA_IBAN");
            text(issues, field + ".budgetCode", tax.budgetCode(), 8, false);
            if (tax.budgetCode() != null && !tax.budgetCode().matches("[0-9]{8}")) issue(issues, field + ".budgetCode", "INVALID_BUDGET_CODE");
            text(issues, "taxes[" + i + "].additionalInfo", tax.additionalInfo(), 140, false);
        }
        if (data.domestic() != null) domestic(issues, data, complete);
        if (data.swift() != null) swift(issues, data.swift(), complete && swift);
        else if (complete && swift) issue(issues, "swift", "REQUIRED");
        if (complete && swift) international(issues, data);
        if (data.regulatory() != null) regulatory(issues, data.regulatory());
        if (!swift && data.type() != null && data.swift() != null) issue(issues, "swift", "ONLY_SWIFT_PAYMENT");
        return List.copyOf(issues);
    }
    private static void party(List<ValidationIssue> issues, String field, Party party, boolean complete, boolean domestic, boolean swift) {
        boolean actual = field.equals("actualPayer") || field.equals("actualBeneficiary");
        text(issues, field + ".name", party.name(), 140, complete);
        text(issues, field + ".account", party.account(), 34, complete && (domestic || swift));
        if (party.account() != null && !party.account().matches("[A-Z0-9]{1,34}")) issue(issues, field + ".account", "INVALID_FORMAT");
        if (domestic && party.account() != null && !validUkrainianIban(party.account())) issue(issues, field + ".account", "INVALID_UA_IBAN");
        text(issues, field + ".taxId", party.taxId(), 20, complete && (domestic || actual));
        if (domestic && party.taxId() != null && !party.taxId().matches("[0-9]{8,10}")) issue(issues, field + ".taxId", "INVALID_FORMAT");
        text(issues, field + ".bankCode", party.bankCode(), 11, complete && domestic);
        if (domestic && party.bankCode() != null && !party.bankCode().matches("[0-9]{6}")) issue(issues, field + ".bankCode", "INVALID_FORMAT");
        if (domestic && validUkrainianIban(party.account()) && party.bankCode() != null && !party.bankCode().equals(party.account().substring(4,10))) issue(issues, field + ".bankCode", "IBAN_BANK_MISMATCH");
        text(issues, field + ".bankName", party.bankName(), 140, complete && (domestic || swift));
        text(issues, field + ".country", party.country(), 2, complete && (swift || actual));
        if (party.country() != null && !COUNTRIES.contains(party.country())) issue(issues, field + ".country", "INVALID_COUNTRY");
        text(issues, field + ".address", party.address(), 140, complete && swift);
        text(issues, field + ".type", party.type(), 3, complete && (domestic || actual));
        if (party.type() != null && !(domestic ? Set.of("U", "F") : Set.of("U", "F", "URO", "FZO")).contains(party.type())) issue(issues, field + ".type", "INVALID_PARTY_TYPE");
        text(issues, field + ".identificationScheme", party.identificationScheme(), 35, false);
        if (party.structuredAddress() != null) address(issues, field + ".structuredAddress", party.structuredAddress());
    }
    /** SWIFT messages carry printable Latin text only, and a mistyped IBAN is otherwise found days later by a foreign bank. */
    private static void international(List<ValidationIssue> issues, PaymentData data) {
        latin(issues, "purpose", data.purpose());
        var party = data.beneficiary();
        if (party != null) {
            latin(issues, "beneficiary.name", party.name());
            latin(issues, "beneficiary.bankName", party.bankName());
            latin(issues, "beneficiary.address", party.address());
            var address = party.structuredAddress();
            if (address != null) {
                latin(issues, "beneficiary.structuredAddress.city", address.city());
                latin(issues, "beneficiary.structuredAddress.street", address.street());
                if (address.country() != null && party.country() != null && !address.country().equals(party.country()))
                    issue(issues, "beneficiary.structuredAddress.country", "COUNTRY_MISMATCH");
            }
        }
        var swift = data.swift();
        if (swift == null) return;
        latin(issues, "swift.beneficiaryBankAddress", swift.beneficiaryBankAddress());
        // An account that starts with the bank's own country code and check digits is an IBAN.
        if (party != null && party.account() != null && validBic(swift.beneficiaryBic())
                && party.account().matches(swift.beneficiaryBic().substring(4, 6) + "[0-9]{2}[A-Z0-9]{11,30}") && !validIbanChecksum(party.account()))
            issue(issues, "beneficiary.account", "INVALID_IBAN_CHECKSUM");
        for (int i = 0; i < swift.correspondents().size(); i++) {
            var c = swift.correspondents().get(i);
            if (c == null) continue;
            latin(issues, "swift.correspondents[" + i + "].bankName", c.bankName());
            latin(issues, "swift.correspondents[" + i + "].address", c.address());
        }
    }
    private static void latin(List<ValidationIssue> issues, String field, String value) {
        if (value != null && !value.matches("[\\x20-\\x7E]*")) issue(issues, field, "LATIN_CHARACTERS_REQUIRED");
    }
    private static boolean validIbanChecksum(String iban) {
        int remainder = 0;
        for (char c : (iban.substring(4) + iban.substring(0, 4)).toCharArray()) {
            int value = Character.digit(c, 36);
            remainder = (remainder * (value > 9 ? 100 : 10) + value) % 97;
        }
        return remainder == 1;
    }
    private static void regulatory(List<ValidationIssue> issues, RegulatoryDetails details) {
        var trade = details.foreignTrade();
        if (trade == null) return;
        text(issues, "regulatory.foreignTrade.contractNumber", trade.contractNumber(), 100, false);
        text(issues, "regulatory.foreignTrade.contractCurrency", trade.contractCurrency(), 3, false);
        if (trade.contractCurrency() != null && !validCurrency(trade.contractCurrency())) issue(issues, "regulatory.foreignTrade.contractCurrency", "INVALID_CURRENCY");
        text(issues, "regulatory.foreignTrade.invoiceNumber", trade.invoiceNumber(), 100, false);
    }
    private static void swift(List<ValidationIssue> issues, SwiftDetails swift, boolean complete) {
        text(issues, "swift.beneficiaryBic", swift.beneficiaryBic(), 11, complete);
        if (swift.beneficiaryBic() != null && !validBic(swift.beneficiaryBic())) issue(issues, "swift.beneficiaryBic", "INVALID_BIC");
        text(issues, "swift.beneficiaryBankAddress", swift.beneficiaryBankAddress(), 140, complete);
        text(issues, "swift.chargeBearer", swift.chargeBearer(), 4, complete);
        if (swift.chargeBearer() != null && !Set.of("DEBT", "SHAR", "CRED").contains(swift.chargeBearer())) issue(issues, "swift.chargeBearer", "INVALID_CHARGE_BEARER");
        required(issues, "swift.feeAccountId", swift.feeAccountId(), complete && !"CRED".equals(swift.chargeBearer()));
        if ("CRED".equals(swift.chargeBearer()) && swift.feeAccountId() != null) issue(issues, "swift.feeAccountId", "NOT_ALLOWED_FOR_CRED");
        text(issues, "swift.operationCode", swift.operationCode(), 32, complete);
        if (swift.correspondents().size() > 2) issue(issues, "swift.correspondents", "TOO_MANY");
        for (int i = 0; i < swift.correspondents().size(); i++) {
            var c = swift.correspondents().get(i); var path = "swift.correspondents[" + i + "]";
            if (c == null) { issue(issues, path, "REQUIRED"); continue; }
            text(issues, path + ".bic", c.bic(), 11, complete);
            if (c.bic() != null && !validBic(c.bic())) issue(issues, path + ".bic", "INVALID_BIC");
            text(issues, path + ".bankName", c.bankName(), 140, complete);
            text(issues, path + ".account", c.account(), 34, false);
            text(issues, path + ".country", c.country(), 2, complete);
            if (c.country() != null && !COUNTRIES.contains(c.country())) issue(issues, path + ".country", "INVALID_COUNTRY");
            text(issues, path + ".address", c.address(), 140, false);
            text(issues, path + ".clearingSystemCode", c.clearingSystemCode(), 32, false);
            text(issues, path + ".clearingBankId", c.clearingBankId(), 35, false);
        }
    }
    public static boolean validUkrainianIban(String account) {
        return UkrainianIban.isValid(account);
    }
    private static void domestic(List<ValidationIssue> issues, PaymentData data, boolean complete) {
        var details = data.domestic();
        required(issues, "domestic.category", details.category(), complete);
        required(issues, "domestic.transferPriority", details.transferPriority(), complete);
        text(issues, "domestic.currencyCode", details.currencyCode(), 3, complete);
        if (details.currencyCode() != null && !"980".equals(details.currencyCode())) issue(issues, "domestic.currencyCode", "UAH_CODE_REQUIRED");
        if (data.currency() != null && !"UAH".equals(data.currency())) issue(issues, "currency", "UAH_REQUIRED");
        if (details.category() != null && data.type() != null) {
            var expected = details.category() == PaymentCategory.OWN_ACCOUNTS ? PaymentType.INTERNAL : PaymentType.DOMESTIC;
            if (data.type() != expected) issue(issues, "type", "CATEGORY_TYPE_MISMATCH");
        }
        if (details.category() == PaymentCategory.BUDGET) {
            if (complete && data.taxes().isEmpty()) issue(issues, "taxes", "BUDGET_DETAILS_REQUIRED");
            for (int i = 0; i < data.taxes().size(); i++) text(issues, "taxes[" + i + "].additionalInfo", data.taxes().get(i).additionalInfo(), 140, complete);
        } else if (!data.taxes().isEmpty()) issue(issues, "taxes", "ONLY_BUDGET_PAYMENT");
        required(issues, "domestic.vatIncluded", details.vatIncluded(), complete);
        if (details.vatRatePercent() != null && (details.vatRatePercent() < 0 || details.vatRatePercent() > 100)) issue(issues, "domestic.vatRatePercent", "INVALID_VAT_RATE");
        if (Boolean.TRUE.equals(details.vatIncluded())) {
            required(issues, "domestic.vatRatePercent", details.vatRatePercent(), complete);
            required(issues, "domestic.vatAmountMinor", details.vatAmountMinor(), complete);
            if (data.amountMinor() != null && data.amountMinor() > 0 && details.vatRatePercent() != null
                    && details.vatRatePercent() >= 0 && details.vatRatePercent() <= 100 && details.vatAmountMinor() != null
                    && details.vatAmountMinor() != IncludedVat.amount(data.amountMinor(), details.vatRatePercent())) issue(issues, "domestic.vatAmountMinor", "VAT_AMOUNT_MISMATCH");
        } else if (Boolean.FALSE.equals(details.vatIncluded()) && ((details.vatRatePercent() != null && details.vatRatePercent() != 0)
                || (details.vatAmountMinor() != null && details.vatAmountMinor() != 0))) issue(issues, "domestic.vatIncluded", "VAT_NOT_INCLUDED");
        if (details.vatAmountMinor() != null && details.vatAmountMinor() < 0) issue(issues, "domestic.vatAmountMinor", "MUST_NOT_BE_NEGATIVE");
        if (data.regulatory() != null && data.regulatory().purposeDetails() != null && data.regulatory().purposeDetails().vat() != null)
            issue(issues, "regulatory.purposeDetails.vat", "DUPLICATE_VAT_DETAILS");
    }
    public static boolean validBic(String bic) { return bic != null && bic.matches("[A-Z]{4}[A-Z]{2}[A-Z0-9]{2}([A-Z0-9]{3})?") && COUNTRIES.contains(bic.substring(4,6)); }
    /** An unknown code stays as it is and is then refused by {@link #validCurrency}. */
    public static String alphabeticCurrency(String currency) { return currency == null ? null : ALPHABETIC.getOrDefault(currency, currency); }
    /** Both codes of a currency, for searching stored payments. */
    public static Set<String> currencyCodes(String currency) {
        String alphabetic = alphabeticCurrency(currency);
        var codes = new java.util.HashSet<>(Set.of(alphabetic));
        ALPHABETIC.forEach((numeric, code) -> { if (code.equals(alphabetic)) codes.add(numeric); });
        return codes;
    }
    public static boolean validCurrency(String currency) {
        if (currency.matches("[0-9]{3}")) return ALPHABETIC.containsKey(currency);
        try { return currency.matches("[A-Z]{3}") && Currency.getInstance(currency).getDefaultFractionDigits() >= 0; }
        catch (IllegalArgumentException e) { return false; }
    }
    private static void address(List<ValidationIssue> issues, String path, PartyAddress address) {
        text(issues, path + ".country", address.country(), 2, false);
        if (address.country() != null && !COUNTRIES.contains(address.country())) issue(issues, path + ".country", "INVALID_COUNTRY");
        text(issues, path + ".region", address.region(), 140, false);
        text(issues, path + ".city", address.city(), 100, false);
        text(issues, path + ".street", address.street(), 100, false);
        text(issues, path + ".building", address.building(), 30, false);
        text(issues, path + ".room", address.room(), 100, false);
        text(issues, path + ".postalCode", address.postalCode(), 100, false);
    }
    private static void required(List<ValidationIssue> issues, String field, Object value, boolean complete) { if (complete && value == null) issue(issues, field, "REQUIRED"); }
    private static void text(List<ValidationIssue> issues, String field, String value, int maximum, boolean complete) {
        if (value == null) { required(issues, field, null, complete); return; }
        if (value.isBlank()) issue(issues, field, "BLANK");
        if (value.codePointCount(0, value.length()) > maximum) issue(issues, field, "TOO_LONG");
        if (value.codePoints().anyMatch(c -> Character.isISOControl(c))) issue(issues, field, "CONTROL_CHARACTER");
    }
    private static void issue(List<ValidationIssue> issues, String field, String code) { issues.add(new ValidationIssue(field, code)); }
}
