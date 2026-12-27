package ua.obs.payment.application;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.ResolverStyle;
import java.util.*;
import java.util.function.Function;
import ua.obs.payment.domain.*;
import ua.obs.payment.integration.PaymentAccount;

/** Builds one payment from a line of the file; problems are collected with the names of the columns or payment fields. */
final class ImportedPayment {
    private static final DateTimeFormatter LOCAL = DateTimeFormatter.ofPattern("dd.MM.uuuu").withResolverStyle(ResolverStyle.STRICT);
    static final Map<PaymentType, List<String>> REQUIRED = Map.of(
            PaymentType.DOMESTIC, List.of("documentno", "documentdate", "payeriban", "amount", "purpose", "payeeaccount"),
            PaymentType.INTERNAL, List.of("documentno", "documentdate", "payeriban", "payeeiban", "amount", "purpose"),
            PaymentType.SWIFT, List.of("documentno", "documentdate", "payeriban", "amount", "currency", "purpose", "payeeaccount", "chargebearer"));
    static final Set<String> KNOWN = Set.of("documentno", "documentdate", "valuedate", "payeriban", "payerfeeaccount", "amount", "currency", "purpose",
            "payeeiban", "payeeaccount", "payeename", "payeeidcode", "payeetype", "payeebankid", "payeebankname", "payeecountry", "payeeaddress",
            "payeebic", "payeebankbic", "payeebankaddress", "chargebearer", "operationcode", "vatrate", "comment");
    final List<ValidationIssue> issues = new ArrayList<>();
    PaymentData data;

    ImportedPayment(PaymentType type, CsvTable.Row row, Map<String, PaymentAccount> accounts, Function<String, List<BeneficiaryDetails>> directory) {
        for (String column : REQUIRED.get(type)) if (row.get(column) == null) issues.add(new ValidationIssue(column, "REQUIRED"));
        String currency = row.get("currency") == null ? "UAH" : row.get("currency").toUpperCase(Locale.ROOT);
        if (!PaymentRules.validCurrency(currency)) { issues.add(new ValidationIssue("currency", "INVALID_CURRENCY")); return; }
        if (currency.matches("[0-9]{3}")) currency = Currency.getAvailableCurrencies().stream().filter(alphaFor(currency)).findFirst().orElseThrow().getCurrencyCode();
        var payer = account(accounts, row, "payeriban", currency);
        var documentDate = date(row, "documentdate", issues); var valueDate = row.get("valuedate") == null ? documentDate : date(row, "valuedate", issues);
        Long amount = amount(row.get("amount"), Currency.getInstance(currency).getDefaultFractionDigits(), issues);
        UUID destination = null; Party party = null; SwiftDetails swift = null; DomesticDetails domestic = null;
        switch (type) {
            case INTERNAL -> {
                var own = account(accounts, row, "payeeiban", currency);
                if (own != null) {
                    destination = own.id();
                    if (currency.equals("UAH") && UkrainianIban.isValid(own.iban())) {
                        party = new Party(own.iban(), own.name(), null, UkrainianIban.bankCode(own.iban()), null, "UA", null);
                        domestic = new DomesticDetails(PaymentCategory.OWN_ACCOUNTS, TransferPriority.STANDARD, "980", false, null, 0L);
                    }
                }
            }
            case DOMESTIC -> {
                if (!currency.equals("UAH")) issues.add(new ValidationIssue("currency", "NATIONAL_CURRENCY_REQUIRED"));
                String account = code(row.get("payeeaccount")), taxId = row.get("payeeidcode");
                var saved = saved(directory, account, taxId, "").map(BeneficiaryDetails::beneficiary).orElse(new Party(null, null, null, null, null, null, null));
                taxId = or(taxId, saved.taxId());
                String derivedType = taxId == null ? null : taxId.length() == 8 ? "U" : "F";
                party = new Party(account, or(row.get("payeename"), saved.name()), taxId,
                        or(or(row.get("payeebankid"), saved.bankCode()), UkrainianIban.isValid(account) ? UkrainianIban.bankCode(account) : null),
                        or(row.get("payeebankname"), saved.bankName()), "UA", or(row.get("payeeaddress"), saved.address()),
                        or(code(row.get("payeetype")), or(saved.type(), derivedType)), saved.identificationScheme(), saved.structuredAddress());
                domestic = vat(row.get("vatrate"), amount);
            }
            case SWIFT -> {
                String account = code(row.get("payeeaccount")), bic = code(or(row.get("payeebankbic"), row.get("payeebic")));
                var saved = saved(directory, account, row.get("payeeidcode"), bic == null ? "" : bic);
                var old = saved.map(BeneficiaryDetails::beneficiary).orElse(new Party(null, null, null, null, null, null, null));
                var bank = saved.map(BeneficiaryDetails::swift).orElse(new BeneficiaryBank(null, null, null));
                party = new Party(account, or(row.get("payeename"), old.name()), or(row.get("payeeidcode"), old.taxId()), old.bankCode(), or(row.get("payeebankname"), old.bankName()),
                        or(code(row.get("payeecountry")), old.country()), or(row.get("payeeaddress"), old.address()), old.type(), old.identificationScheme(), old.structuredAddress());
                var fee = row.get("payerfeeaccount") == null ? null : account(accounts, row, "payerfeeaccount", "UAH");
                swift = new SwiftDetails(or(bic, bank.beneficiaryBic()), or(row.get("payeebankaddress"), bank.beneficiaryBankAddress()), bearer(row.get("chargebearer")),
                        fee == null ? null : fee.id(), row.get("operationcode"), bank.correspondents());
            }
            default -> throw new PaymentProblem(400, "UNSUPPORTED_IMPORT_TYPE");
        }
        data = new PaymentData(type, payer == null ? null : payer.id(), destination, row.get("documentno"), documentDate, valueDate, amount, currency,
                row.get("purpose"), party, List.of(), null, null, swift, null, domestic);
        // A missing required column is already reported under its own name.
        var absent = new HashSet<String>();
        if (payer == null) absent.add("sourceAccountId");
        if (destination == null) absent.add("destinationAccountId");
        if (documentDate == null) absent.addAll(List.of("documentDate", "valueDate"));
        if (valueDate == null) absent.add("valueDate");
        if (amount == null) absent.add("amountMinor");
        if (row.get("documentno") == null) absent.add("documentNumber");
        if (row.get("purpose") == null) absent.add("purpose");
        if (row.get("payeeaccount") == null) absent.add("beneficiary.account");
        if (swift != null && swift.chargeBearer() == null) absent.add("swift.chargeBearer");
        for (var issue : PaymentRules.validate(data, true)) if (!(issue.code().equals("REQUIRED") && absent.contains(issue.field()))) issues.add(issue);
    }
    private static java.util.function.Predicate<Currency> alphaFor(String numeric) { return currency -> currency.getNumericCodeAsString().equals(numeric); }

    /** Fills only what the file left out, and only when the directory leaves no choice between recipients. */
    private static Optional<BeneficiaryDetails> saved(Function<String, List<BeneficiaryDetails>> directory, String account, String taxId, String bic) {
        if (account == null) return Optional.empty();
        var found = directory.apply(account).stream().filter(entry -> (taxId == null || taxId.equals(entry.taxId())) && (bic.isEmpty() || bic.equals(entry.bic()))).toList();
        return found.size() == 1 ? Optional.of(found.getFirst()) : Optional.empty();
    }
    /** One IBAN may hold several currencies, so both identify the account. */
    private PaymentAccount account(Map<String, PaymentAccount> accounts, CsvTable.Row row, String column, String currency) {
        String iban = code(row.get(column));
        if (iban == null) return null;
        var found = accounts.get(iban + ":" + currency);
        if (found == null) issues.add(new ValidationIssue(column, "ACCOUNT_NOT_FOUND"));
        return found;
    }
    static LocalDate date(CsvTable.Row row, String column, List<ValidationIssue> issues) {
        String value = row.get(column);
        if (value == null) return null;
        try { return value.contains(".") ? LocalDate.parse(value, LOCAL) : LocalDate.parse(value); }
        catch (java.time.format.DateTimeParseException invalid) { issues.add(new ValidationIssue(column, "INVALID_DATE")); return null; }
    }
    /** The last separator is the decimal one; an amount that then has too many decimals is refused rather than guessed. */
    static Long amount(String raw, int decimals, List<ValidationIssue> issues) {
        if (raw == null) return null;
        String value = raw.replaceAll("[\\s\\u00A0\\u202F']", "");
        int comma = value.lastIndexOf(','), dot = value.lastIndexOf('.');
        if (comma >= 0 && dot >= 0) value = value.replace(comma > dot ? "." : ",", "");
        value = value.replace(',', '.');
        try {
            if (!value.matches("[0-9]{1,16}(\\.[0-9]{1,3})?")) throw new ArithmeticException();
            long minor = new BigDecimal(value).movePointRight(decimals).longValueExact();
            if (minor > 0) return minor;
        } catch (ArithmeticException invalid) { /* reported below */ }
        issues.add(new ValidationIssue("amount", "INVALID_AMOUNT"));
        return null;
    }
    private DomesticDetails vat(String raw, Long amount) {
        if (raw == null) return null;
        String value = raw.replace("%", "").strip();
        if (!value.matches("[0-9]{1,3}") || Integer.parseInt(value) > 100) { issues.add(new ValidationIssue("vatrate", "INVALID_VAT_RATE")); return null; }
        int rate = Integer.parseInt(value);
        return new DomesticDetails(PaymentCategory.COUNTERPARTY, TransferPriority.STANDARD, "980", rate > 0, rate,
                rate == 0 ? Long.valueOf(0) : amount == null ? null : Long.valueOf(IncludedVat.amount(amount, rate)));
    }
    private String bearer(String value) {
        if (value == null) return null;
        String result = switch (value.toUpperCase(Locale.ROOT)) { case "OUR", "DEBT" -> "DEBT"; case "BEN", "CRED" -> "CRED"; case "SHA", "SHAR" -> "SHAR"; default -> null; };
        if (result == null) issues.add(new ValidationIssue("chargebearer", "INVALID_CHARGE_BEARER"));
        return result;
    }
    static String code(String value) { return value == null ? null : value.replaceAll("\\s", "").toUpperCase(Locale.ROOT); }
    private static String or(String value, String fallback) { return value == null ? fallback : value; }
}
