package ua.obs.payment.domain;

import org.junit.jupiter.api.Test;
import java.time.LocalDate;
import java.util.*;
import static org.assertj.core.api.Assertions.assertThat;

class PaymentRulesTest {
    private static final UUID SOURCE = UUID.fromString("01991df1-1000-7000-8000-000000000001");
    private static final UUID DESTINATION = UUID.fromString("01991df1-1000-7000-8000-000000000002");
    private static final LocalDate DATE = LocalDate.of(2026, 10, 8);
    private static final Party BENEFICIARY = new Party("UA713223130000026000999010090", "Одержувач", "12345678", "322313", "Банк", "UA", null, "U", "USRC", null);
    @Test void incompleteDraftIsAllowedButCannotBecomeReady() {
        var draft = new PaymentData(null, null, null, null, null, null, null, null, null, null, null, null, null, null);
        assertThat(PaymentRules.validate(draft, false)).isEmpty();
        assertThat(PaymentRules.validate(draft, true)).extracting(ValidationIssue::field).contains("type", "sourceAccountId", "amountMinor", "purpose");
    }
    @Test void draftStructuralConstraintsRejectUnsafeOrContradictoryValues() {
        var data = new PaymentData(PaymentType.DOMESTIC, SOURCE, DESTINATION, "A\nB", DATE, DATE.minusDays(1), -1L,
                "ZZZ", "a".repeat(421), BENEFICIARY, List.of(), null, null, null);
        assertThat(PaymentRules.validate(data, false)).extracting(ValidationIssue::code).contains("CONTROL_CHARACTER", "BEFORE_DOCUMENT_DATE", "MUST_BE_POSITIVE", "INVALID_CURRENCY", "TOO_LONG", "ONLY_INTERNAL_PAYMENT");
    }
    @Test void validDomesticInstructionAcceptsBothNationalCurrencyRepresentations() {
        assertThat(PaymentRules.validUkrainianIban(BENEFICIARY.account())).isTrue();
        assertThat(PaymentRules.validate(domestic(BENEFICIARY, "UAH", List.of()), true)).isEmpty();
        assertThat(PaymentRules.validate(domestic(BENEFICIARY, "980", List.of()), true)).isEmpty();
        assertThat(domestic(BENEFICIARY, "980", List.of()).withAlphabeticCurrency()).isEqualTo(domestic(BENEFICIARY, "UAH", List.of()));
        assertThat(PaymentRules.alphabeticCurrency("840")).isEqualTo("USD");
        assertThat(PaymentRules.currencyCodes("980")).containsExactlyInAnyOrder("UAH", "980");
        // Unknown and unset codes are left for validation to refuse.
        assertThat(PaymentRules.alphabeticCurrency("000")).isEqualTo("000");
        assertThat(PaymentRules.validCurrency("000")).isFalse();
        assertThat(PaymentRules.alphabeticCurrency(null)).isNull();
    }
    @Test void domesticChecksumAndBankMismatchAreRejected() {
        var wrong = new Party("UA703223130000026000999010090", BENEFICIARY.name(), BENEFICIARY.taxId(), "322313", "Банк", "UA", null, "U", null, null);
        assertThat(PaymentRules.validate(domestic(wrong, "UAH", List.of()), true)).extracting(ValidationIssue::code).contains("INVALID_UA_IBAN");
        var bankMismatch = new Party(BENEFICIARY.account(), BENEFICIARY.name(), BENEFICIARY.taxId(), "300001", "Банк", "UA", null, "U", null, null);
        assertThat(PaymentRules.validate(domestic(bankMismatch, "UAH", List.of()), true)).extracting(ValidationIssue::code).contains("IBAN_BANK_MISMATCH");
    }
    @Test void completeDomesticRequiresBeneficiaryTypeAndCurrency() {
        var old = new Party(BENEFICIARY.account(), BENEFICIARY.name(), BENEFICIARY.taxId(), BENEFICIARY.bankCode(), BENEFICIARY.bankName(), "UA", null);
        assertThat(PaymentRules.validate(domestic(old, "USD", List.of()), true)).contains(new ValidationIssue("beneficiary.type", "REQUIRED"), new ValidationIssue("currency", "NATIONAL_CURRENCY_REQUIRED"));
    }
    @Test void internalRequiresDifferentDestinationAndNoTaxBlock() {
        var internal = new PaymentData(PaymentType.INTERNAL, SOURCE, SOURCE, "INTERNAL", DATE, DATE, 1L, "EUR", "Transfer", null, List.of(new TaxInfo("101", null)), null, null, null);
        assertThat(PaymentRules.validate(internal, true)).extracting(ValidationIssue::code).contains("SAME_AS_SOURCE", "ONLY_NATIONAL_DOMESTIC_PAYMENT");
    }
    @Test void domesticTaxBlockChecksCodesAmountsAndIban() {
        var tax = new TaxInfo("xyz", "info", -1L, null, null, "UA000", "ABC");
        assertThat(PaymentRules.validate(domestic(BENEFICIARY, "UAH", List.of(tax)), true)).extracting(ValidationIssue::code).contains("INVALID_TAX_CODE", "MUST_NOT_BE_NEGATIVE", "INVALID_UA_IBAN", "INVALID_BUDGET_CODE");
        assertThat(PaymentRules.validate(domestic(BENEFICIARY, "UAH", List.of(new TaxInfo("101", "Податок", 1L, null, null, BENEFICIARY.account(), "11010100"))), true)).isEmpty();
    }
    @Test void swiftRequiresBicChargesFeeAccountAndAcceptsWholeUnitCurrencies() {
        var beneficiary = new Party("DE89370400440532013000", "Recipient", null, null, "Bank", "DE", "Berlin");
        var swift = new SwiftDetails("COBADEFFXXX", "Berlin", "SHAR", DESTINATION, "SERV", List.of());
        for (String currency : List.of("JPY", "392", "HUF", "348")) {
            var data = new PaymentData(PaymentType.SWIFT, SOURCE, null, "SWIFT", DATE, DATE, 1L, currency, "Services", beneficiary, List.of(), null, null, swift);
            assertThat(PaymentRules.validate(data, true)).as(currency).isEmpty();
        }
        var invalid = new SwiftDetails("SHORT", "Berlin", "OUR", null, null, List.of());
        var data = new PaymentData(PaymentType.SWIFT, SOURCE, null, "SWIFT", DATE, DATE, 1L, "USD", "Services", beneficiary, List.of(), null, null, invalid);
        assertThat(PaymentRules.validate(data, true)).extracting(ValidationIssue::code).contains("INVALID_BIC", "INVALID_CHARGE_BEARER", "REQUIRED");
    }
    @Test void swiftCorrespondentsAreBoundedAndStructuredAddressIsValidated() {
        var correspondent = new Correspondent("COBADEFFXXX", "Bank", null, "DE", null, null, null);
        var details = new SwiftDetails("COBADEFFXXX", "Berlin", "DEBT", DESTINATION, "SERV", List.of(correspondent, correspondent, correspondent));
        var beneficiary = new Party("DE89370400440532013000", "Recipient", null, null, "Bank", "DE", "Berlin", null, null,
                new PartyAddress("ZZ", null, "a".repeat(101), null, null, null, null));
        var data = new PaymentData(PaymentType.SWIFT, SOURCE, null, "SWIFT", DATE, DATE, 1L, "EUR", "Services", beneficiary, List.of(), null, null, details);
        assertThat(PaymentRules.validate(data, true)).extracting(ValidationIssue::code).contains("TOO_MANY", "INVALID_COUNTRY", "TOO_LONG");
    }
    @Test void swiftCredHasNoFeeAccountAndOperationCodeIsRequired() {
        var beneficiary = new Party("DE89370400440532013000", "Recipient", null, null, "Bank", "DE", "Berlin");
        var data = new PaymentData(PaymentType.SWIFT, SOURCE, null, "SWIFT", DATE, DATE, 1L, "EUR", "Services", beneficiary, List.of(), null, null,
                new SwiftDetails("COBADEFFXXX", "Berlin", "CRED", null, "SERV", List.of()));
        assertThat(PaymentRules.validate(data, true)).isEmpty();
        var invalid = new PaymentData(data.type(), SOURCE, null, data.documentNumber(), DATE, DATE, 1L, "EUR", data.purpose(), beneficiary, List.of(), null, null,
                new SwiftDetails("COBADEFFXXX", "Berlin", "CRED", DESTINATION, null, List.of()));
        assertThat(PaymentRules.validate(invalid, true)).contains(new ValidationIssue("swift.feeAccountId", "NOT_ALLOWED_FOR_CRED"), new ValidationIssue("swift.operationCode", "REQUIRED"));
    }
    @Test void swiftNeedsLatinTextAConsistentAddressAndAValidIbanButDraftsMayBeUnfinished() {
        assertThat(PaymentRules.validate(swift("DE89370400440532013000", "Recipient", "DE", "Invoice 1"), true)).isEmpty();
        // Countries without IBAN keep their own account formats.
        assertThat(PaymentRules.validate(swift("123456789", "Recipient", "DE", "Invoice 1"), true)).isEmpty();
        var invalid = swift("DE89370400440532013001", "Отримувач", "FR", "Оплата");
        assertThat(PaymentRules.validate(invalid, true)).containsExactlyInAnyOrder(
                new ValidationIssue("beneficiary.account", "INVALID_IBAN_CHECKSUM"),
                new ValidationIssue("beneficiary.name", "LATIN_CHARACTERS_REQUIRED"),
                new ValidationIssue("beneficiary.structuredAddress.country", "COUNTRY_MISMATCH"),
                new ValidationIssue("purpose", "LATIN_CHARACTERS_REQUIRED"));
        assertThat(PaymentRules.validate(invalid, false)).isEmpty();
    }
    @Test void foreignTradeReferencesAreBounded() {
        var data = swift("DE89370400440532013000", "Recipient", "DE", "Invoice 1");
        var regulatory = new RegulatoryDetails(null, new ForeignTradeDetails("C".repeat(101), DATE, "ZZZ", " ", DATE), List.of());
        assertThat(PaymentRules.validate(new PaymentData(data.type(), SOURCE, null, "SWIFT", DATE, DATE, 1L, "EUR", data.purpose(),
                data.beneficiary(), List.of(), null, null, data.swift(), regulatory), false)).extracting(ValidationIssue::code)
                .containsExactly("TOO_LONG", "INVALID_CURRENCY", "BLANK");
    }
    private static PaymentData swift(String account, String name, String addressCountry, String purpose) {
        var beneficiary = new Party(account, name, null, null, "Bank", "DE", "Main str. 1, Berlin", null, null,
                new PartyAddress(addressCountry, null, "Berlin", "Main str.", "1", null, "10115"));
        return new PaymentData(PaymentType.SWIFT, SOURCE, null, "SWIFT", DATE, DATE, 1L, "EUR", purpose, beneficiary, List.of(), null, null,
                new SwiftDetails("COBADEFFXXX", "Berlin", "SHAR", DESTINATION, "SERV", List.of()));
    }
    @Test void actualParticipantCannotRemainPartiallyFilledAtReady() {
        var data = domestic(BENEFICIARY, "UAH", List.of());
        var actual = new Party(null, "Participant", null, null, null, null, null);
        var instruction = new PaymentData(data.type(), SOURCE, null, data.documentNumber(), DATE, DATE, data.amountMinor(), data.currency(), data.purpose(), BENEFICIARY,
                List.of(), actual, null, null);
        assertThat(PaymentRules.validate(instruction, true)).contains(new ValidationIssue("actualPayer.taxId", "REQUIRED"), new ValidationIssue("actualPayer.type", "REQUIRED"), new ValidationIssue("actualPayer.country", "REQUIRED"));
    }
    private static PaymentData domestic(Party party, String currency, List<TaxInfo> taxes) { return new PaymentData(PaymentType.DOMESTIC, SOURCE, null, "PAY-1", DATE, DATE, 100L, currency, "Оплата", party, taxes, null, null, null); }
}
