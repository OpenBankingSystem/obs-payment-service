package ua.obs.payment.application;

import static org.assertj.core.api.Assertions.*;

import java.nio.charset.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import ua.obs.payment.domain.*;
import ua.obs.payment.integration.PaymentAccount;

class CsvTableTest {
    private static final UUID OWN = UUID.randomUUID(), SAVINGS = UUID.randomUUID();
    private static final String IBAN = "UA023223130000000000000000029", OTHER = "UA713223130000026000999010090";
    private static final Map<String, PaymentAccount> ACCOUNTS = Map.of(IBAN + ":UAH", new PaymentAccount(OWN, IBAN, "Own", "UAH", null),
            IBAN + ":EUR", new PaymentAccount(SAVINGS, IBAN, "Own", "EUR", null), OTHER + ":UAH", new PaymentAccount(SAVINGS, OTHER, "Own", "UAH", null));
    private static CsvTable read(String text) { return CsvTable.read(text.getBytes(StandardCharsets.UTF_8), 10); }
    private static ImportedPayment domestic(String changes) {
        var values = new LinkedHashMap<>(Map.of("documentno", "1", "documentdate", "26.12.2026", "payeriban", IBAN, "amount", "100", "purpose", "Оплата", "payeeaccount", OTHER,
                "payeename", "ТОВ", "payeeidcode", "12345678", "payeebankname", "Банк"));
        for (String change : changes.split("\\|")) if (!change.isEmpty()) { var parts = change.split("=", 2); if (parts[1].isEmpty()) values.remove(parts[0]); else values.put(parts[0], parts[1]); }
        return new ImportedPayment(PaymentType.DOMESTIC, new CsvTable.Row(2, values), ACCOUNTS, account -> List.of());
    }

    @Test void readsSpreadsheetVariants() {
        var quoted = read("\uFEFFDocumentNo;Purpose\r\n1;\"Оплата; рахунок \"\"7\"\"\nдруга частина\"\r\n;\r\n2;x\r\n").rows();
        assertThat(quoted).extracting(CsvTable.Row::line).containsExactly(2, 5);
        assertThat(quoted.getFirst().get("purpose")).isEqualTo("Оплата; рахунок \"7\"\nдруга частина");
        assertThat(CsvTable.read("documentno,purpose\n1,Оренда".getBytes(Charset.forName("windows-1251")), 10).rows().getFirst().get("purpose")).isEqualTo("Оренда");
        assertThat(read("a\tb\n1\t2").rows().getFirst().get("b")).isEqualTo("2");
        for (var bad : Map.of("", "IMPORT_FILE_EMPTY", "a;b\n", "IMPORT_FILE_EMPTY", "a;a\n1;2", "IMPORT_DUPLICATE_COLUMN", "a;b\n1;2;3", "IMPORT_LINE_TOO_LONG", "a;b\n1;\"2", "IMPORT_UNCLOSED_QUOTE",
                "a\n" + "1\n".repeat(11), "IMPORT_TOO_MANY_ROWS").entrySet())
            assertThatThrownBy(() -> read(bad.getKey())).as(bad.getKey()).hasMessage(bad.getValue());
    }
    @Test void amountsAreNeverGuessed() {
        for (var good : Map.of("1 234,56", 123456L, "1,234.56", 123456L, "1.234,56", 123456L, "100", 10000L, "0.5", 50L).entrySet())
            assertThat(domestic("amount=" + good.getKey()).data.amountMinor()).as(good.getKey()).isEqualTo(good.getValue());
        for (String bad : List.of("1,234", "1.234.567", "0", "-5", "1e3", "12 грн", "99999999999999999999")) {
            var payment = domestic("amount=" + bad);
            assertThat(payment.issues).as(bad).containsExactly(new ValidationIssue("amount", "INVALID_AMOUNT"));
        }
    }
    @Test void domesticLineIsCompletedOrExplained() {
        var payment = domestic("vatrate=20%");
        assertThat(payment.issues).isEmpty();
        assertThat(payment.data.sourceAccountId()).isEqualTo(OWN); assertThat(payment.data.valueDate()).isEqualTo("2026-12-26");
        assertThat(payment.data.beneficiary().bankCode()).isEqualTo("322313"); assertThat(payment.data.beneficiary().type()).isEqualTo("U");
        assertThat(payment.data.domestic().vatAmountMinor()).isEqualTo(1667);
        assertThat(domestic("payeeaccount=UA723223130000026000999010090").issues).contains(new ValidationIssue("beneficiary.account", "INVALID_UA_IBAN"));
        assertThat(domestic("payeriban=" + OTHER.replace("71", "72")).issues).containsExactly(new ValidationIssue("payeriban", "ACCOUNT_NOT_FOUND"));
        assertThat(domestic("documentdate=31.02.2026").issues).containsExactly(new ValidationIssue("documentdate", "INVALID_DATE"));
        assertThat(domestic("purpose=").issues).containsExactly(new ValidationIssue("purpose", "REQUIRED"));
        assertThat(domestic("payeename=").issues).containsExactly(new ValidationIssue("beneficiary.name", "REQUIRED"));
        assertThat(domestic("currency=USD").issues).contains(new ValidationIssue("currency", "NATIONAL_CURRENCY_REQUIRED"));
    }
    @Test void directoryFillsOnlyMissingRequisitesOfAnUnambiguousRecipient() {
        var values = Map.of("documentno", "1", "documentdate", "2026-12-26", "payeriban", IBAN, "amount", "1", "purpose", "x", "payeeaccount", OTHER, "payeename", "З файлу");
        var one = new BeneficiaryDetails(PaymentType.DOMESTIC, new Party(OTHER, "З довідника", "12345678", "322313", "Банк", "UA", null, "U", null, null), null);
        var two = new BeneficiaryDetails(PaymentType.DOMESTIC, new Party(OTHER, "Інший", "1234567890", "322313", "Банк", "UA", null, "F", null, null), null);
        var filled = new ImportedPayment(PaymentType.DOMESTIC, new CsvTable.Row(2, values), ACCOUNTS, account -> List.of(one));
        assertThat(filled.issues).isEmpty(); assertThat(filled.data.beneficiary().name()).isEqualTo("З файлу"); assertThat(filled.data.beneficiary().taxId()).isEqualTo("12345678");
        assertThat(new ImportedPayment(PaymentType.DOMESTIC, new CsvTable.Row(2, values), ACCOUNTS, account -> List.of(one, two)).issues).contains(new ValidationIssue("beneficiary.taxId", "REQUIRED"));
    }
    @Test void internalAndSwiftLinesUseTheAccountOfTheirCurrency() {
        var internal = new ImportedPayment(PaymentType.INTERNAL, new CsvTable.Row(2, Map.of("documentno", "1", "documentdate", "2026-12-26", "payeriban", IBAN, "payeeiban", OTHER, "amount", "1", "purpose", "x")), ACCOUNTS, account -> List.of());
        assertThat(internal.issues).isEmpty(); assertThat(internal.data.destinationAccountId()).isEqualTo(SAVINGS); assertThat(internal.data.domestic().category()).isEqualTo(PaymentCategory.OWN_ACCOUNTS);
        var values = new HashMap<>(Map.of("documentno", "S1", "documentdate", "2026-12-26", "payeriban", IBAN, "amount", "10", "currency", "EUR", "purpose", "Invoice", "payeeaccount", "DE89370400440532013000", "payeename", "Supplier", "chargebearer", "SHA"));
        values.putAll(Map.of("payeebankbic", "COBADEFFXXX", "payeebankname", "Bank", "payeebankaddress", "Frankfurt", "payeecountry", "DE", "payeeaddress", "Berlin", "payerfeeaccount", IBAN, "operationcode", "2507"));
        var swift = new ImportedPayment(PaymentType.SWIFT, new CsvTable.Row(2, values), ACCOUNTS, account -> List.of());
        assertThat(swift.issues).isEmpty(); assertThat(swift.data.sourceAccountId()).isEqualTo(SAVINGS); assertThat(swift.data.swift().feeAccountId()).isEqualTo(OWN); assertThat(swift.data.swift().chargeBearer()).isEqualTo("SHAR");
    }
}
