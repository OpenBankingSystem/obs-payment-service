package ua.obs.payment.integration.reference;

import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;
import static ua.obs.payment.integration.reference.PaymentReferenceData.LookupStatus.UNAVAILABLE;

class StubPaymentReferenceDataTest {
    private final PaymentReferenceData reference = new StubPaymentReferenceData();
    private static final LocalDate DATE = LocalDate.of(2026, 10, 9);

    @Test
    void acceptsAlphaAndNumericIsoIdentifiersWithCurrencySpecificPrecision() {
        var hryvnia = new PaymentReferenceData.CurrencyDefinition("UAH", "980", 2);
        assertThat(reference.currency("UAH")).contains(hryvnia);
        assertThat(reference.currency("980")).contains(hryvnia);
        var yen = new PaymentReferenceData.CurrencyDefinition("JPY", "392", 0);
        assertThat(reference.currency("JPY")).contains(yen);
        assertThat(reference.currency("392")).contains(yen);
        var dinar = new PaymentReferenceData.CurrencyDefinition("BHD", "048", 3);
        assertThat(reference.currency("BHD")).contains(dinar);
        assertThat(reference.currency("048")).contains(dinar);
    }

    @Test
    void rejectsUnknownMalformedAndNonMonetaryCurrencyIdentifiers() {
        for (var code : List.of("ZZZ", "000", "usd", " USD", "US", "48", "XXXX", "XXX")) {
            assertThat(reference.currency(code)).as(code).isEmpty();
        }
        assertThat(reference.currency(null)).isEmpty();
    }

    @Test
    void providesOnlyBaselineCountryMetadataAndNoAuthoritativeIbanLengths() {
        assertThat(reference.countryExists("UA")).isTrue();
        assertThat(reference.countryExists("DE")).isTrue();
        assertThat(reference.countryExists("ZZ")).isFalse();
        assertThat(reference.countryExists("ua")).isFalse();
        assertThat(reference.countryExists(null)).isFalse();
        assertThat(reference.ibanLength("UA")).isEmpty();
        assertThat(reference.ibanLength("DE")).isEmpty();
    }

    @Test
    void neverClaimsAuthoritativeRegistryMembershipOrRates() {
        assertThat(reference.stub()).isTrue();
        assertThat(reference.bankCode("322313")).isEqualTo(UNAVAILABLE);
        assertThat(reference.bic("COBADEFFXXX")).isEqualTo(UNAVAILABLE);
        assertThat(reference.taxPaymentCode("101")).isEqualTo(UNAVAILABLE);
        assertThat(reference.swiftOperationCode("SERV")).isEqualTo(UNAVAILABLE);
        assertThat(reference.taxPaymentCode("999")).isEqualTo(UNAVAILABLE);
        assertThat(reference.officialRate("USD", DATE)).isEmpty();
        assertThat(reference.officialRate("UAH", DATE)).isEmpty();
    }
}
