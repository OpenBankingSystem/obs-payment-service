package ua.obs.payment.application;

import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import ua.obs.payment.domain.*;
import ua.obs.payment.integration.reference.PaymentReferenceData;
import ua.obs.payment.integration.reference.PaymentReferenceData.LookupStatus;
import ua.obs.payment.integration.reference.StubPaymentReferenceData;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class PaymentReferenceChecksTest {
    private static final UUID SOURCE = UUID.randomUUID();
    private static final LocalDate DATE = LocalDate.of(2026, 12, 24);
    // Already 25 December in Kyiv.
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-24T22:30:00Z"), ZoneOffset.UTC);
    private final PaymentReferenceData reference = mock(PaymentReferenceData.class);
    private final PaymentReferenceChecks checks = new PaymentReferenceChecks(reference, CLOCK, new BigDecimal("400000"));

    @BeforeEach void known() {
        var iso = new StubPaymentReferenceData();
        when(reference.currency(any())).thenAnswer(call -> iso.currency(call.getArgument(0)));
        when(reference.bankCode(any())).thenReturn(LookupStatus.FOUND);
        when(reference.bic(any())).thenReturn(LookupStatus.FOUND);
        when(reference.swiftOperationCode(any())).thenReturn(LookupStatus.FOUND);
        when(reference.taxPaymentCode(any())).thenReturn(LookupStatus.FOUND);
        when(reference.ibanLength("DE")).thenReturn(Optional.of(22));
        when(reference.officialRate("EUR", LocalDate.of(2026, 12, 25))).thenReturn(Optional.of(new PaymentReferenceData.OfficialRate("EUR", DATE, new BigDecimal("50.1234"))));
        when(reference.officialRate(eq("JPY"), any())).thenReturn(Optional.of(new PaymentReferenceData.OfficialRate("JPY", DATE, new BigDecimal("0.29"))));
    }

    @Test void codesMissingFromLoadedDirectoriesAreErrors() {
        when(reference.bankCode("322313")).thenReturn(LookupStatus.NOT_FOUND);
        when(reference.taxPaymentCode("999")).thenReturn(LookupStatus.NOT_FOUND);
        assertThat(checks.check(domestic("999")).issues()).containsExactly(new ValidationIssue("beneficiary.bankCode", "BANK_NOT_OPERATING"),
                new ValidationIssue("taxes[0].code", "UNKNOWN_TAX_CODE"));
        when(reference.swiftOperationCode("0000")).thenReturn(LookupStatus.NOT_FOUND);
        when(reference.bic("CHASUS33")).thenReturn(LookupStatus.NOT_FOUND);
        when(reference.ibanLength("DE")).thenReturn(Optional.of(23));
        assertThat(checks.check(swift("EUR", 100, "0000", null)).issues()).containsExactly(new ValidationIssue("swift.operationCode", "UNKNOWN_OPERATION_CODE"),
                new ValidationIssue("swift.correspondents[0].bic", "UNKNOWN_BIC"), new ValidationIssue("beneficiary.account", "INVALID_IBAN_LENGTH"));
    }

    @Test void directoriesThatCannotAnswerOnlyWarn() {
        var unconnected = new PaymentReferenceChecks(new StubPaymentReferenceData(), CLOCK, new BigDecimal("400000"));
        var result = unconnected.check(swift("EUR", 100, "2507", null));
        assertThat(result.issues()).isEmpty();
        assertThat(result.warnings()).extracting(ValidationIssue::field).containsExactly("swift.operationCode", "swift.beneficiaryBic", "swift.correspondents[0].bic");
        assertThat(result.warnings()).extracting(ValidationIssue::code).containsOnly("NOT_VERIFIED");
        assertThat(result.assessment()).isEqualTo(new RegulatoryAssessment(null, null, null, true));
    }

    @Test void equivalentUsesTheRateInForceInKyivAndTheCurrencysMinorUnits() {
        assertThat(checks.check(swift("EUR", 100_01, "2507", null)).assessment()).isEqualTo(new RegulatoryAssessment("5012.841234", false, false, false));
        assertThat(checks.check(swift("JPY", 1000, "2507", null)).assessment().uahEquivalent()).isEqualTo("290");
        assertThat(checks.check(domestic("101")).assessment()).isEqualTo(new RegulatoryAssessment("400000", true, false, false));
    }

    @Test void supervisionIsStatedOnlyWhenItFollowsFromTheData() {
        var trade = new RegulatoryDetails(null, new ForeignTradeDetails("C-1", DATE, "EUR", null, null), List.of());
        assertThat(checks.check(swift("EUR", 1_000_000_00, "2507", trade)).assessment().currencySupervisionRequired()).isTrue();
        assertThat(checks.check(swift("EUR", 1_000_000_00, "2507", null)).assessment().currencySupervisionRequired()).isNull();
        assertThat(checks.check(swift("EUR", 1_00, "2507", trade)).assessment().currencySupervisionRequired()).isFalse();
    }

    private static PaymentData domestic(String taxCode) {
        return new PaymentData(PaymentType.DOMESTIC, SOURCE, null, "P-1", DATE, DATE, 400_000_00L, "UAH", "Податок",
                new Party("UA713223130000026000999010090", "ТОВ", "12345678", "322313", "Банк", "UA", null, "U", null, null),
                List.of(new TaxInfo(taxCode, "x")), null, null, null);
    }
    private static PaymentData swift(String currency, long amount, String operation, RegulatoryDetails regulatory) {
        return new PaymentData(PaymentType.SWIFT, SOURCE, null, "SW-1", DATE, DATE, amount, currency, "Invoice",
                new Party("DE89370400440532013000", "Supplier", null, null, "Bank", "DE", "Berlin"), List.of(), null, null,
                new SwiftDetails("COBADEFFXXX", "Frankfurt", "SHAR", SOURCE, operation,
                        List.of(new Correspondent("CHASUS33", "Chase", null, "US", null, null, null))), regulatory);
    }
}
