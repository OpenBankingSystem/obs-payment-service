package ua.obs.payment.domain;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

class UkrainianIbanTest {
    private static final String IBAN = "UA713223130000026000999010090";

    @Test void acceptsUkrainianExampleAndExtractsBankCode() {
        assertThat(UkrainianIban.isValid(IBAN)).isTrue();
        assertThat(UkrainianIban.normalize(IBAN)).isEqualTo(IBAN);
        assertThat(UkrainianIban.bankCode(IBAN)).isEqualTo("322313");
    }

    @Test void rejectsChecksumMutationsAndNonElectronicFormat() {
        for (String invalid : List.of("UA703223130000026000999010090", "UA713223130000026000999010091",
                IBAN.substring(0, 28), IBAN + "0", "DE89370400440532013000", IBAN.toLowerCase(),
                "UA71 3223 1300 0002 6000 9990 1009 0", "", " ")) {
            assertThat(UkrainianIban.isValid(invalid)).as(invalid).isFalse();
            assertThatIllegalArgumentException().isThrownBy(() -> UkrainianIban.bankCode(invalid));
        }
        assertThat(UkrainianIban.isValid(null)).isFalse();
        assertThatIllegalArgumentException().isThrownBy(() -> UkrainianIban.bankCode(null));
    }

    @Test void normalizesAsciiSpacesAndAsciiCountryLetterCase() {
        for (String formatted : List.of("ua71 3223 1300 0002 6000 9990 1009 0",
                "  Ua71  3223130000026000999010090  ", "uA713223130000026000999010090")) {
            assertThat(UkrainianIban.normalize(formatted)).as(formatted).isEqualTo(IBAN);
        }
    }

    @Test void rejectsNonCanonicalCheckDigitsEvenWhenMod97WouldAcceptThem() {
        for (String canonical : List.of("UA023223130000000000000000029", "UA983223130000000000000000047",
                "UA973223130000000000000000065")) {
            assertThat(UkrainianIban.isValid(canonical)).as(canonical).isTrue();
        }
        // Check digits 99, 01 and 00 are congruent modulo 97 to 02, 98 and 97.
        for (String invalid : List.of("UA993223130000000000000000029", "UA013223130000000000000000047",
                "UA003223130000000000000000065")) {
            assertThat(UkrainianIban.isValid(invalid)).as(invalid).isFalse();
            assertThatIllegalArgumentException().isThrownBy(() -> UkrainianIban.normalize(invalid));
        }
    }

    @Test void rejectsUnicodeAndControlCharactersInsteadOfSilentlyNormalizingThem() {
        for (String invalid : List.of("UА713223130000026000999010090", "ＵＡ713223130000026000999010090",
                "UA７13223130000026000999010090", "UA٧13223130000026000999010090",
                "UA71\u00a03223130000026000999010090", "UA71\u20073223130000026000999010090",
                "UA71\t3223130000026000999010090", IBAN + "\n", "\r" + IBAN,
                "UA71-3223130000026000999010090", "UA71\u200b3223130000026000999010090")) {
            assertThat(UkrainianIban.isValid(invalid)).as(invalid).isFalse();
            assertThatIllegalArgumentException().isThrownBy(() -> UkrainianIban.normalize(invalid));
        }
    }

    @Test void normalizationRejectsInvalidAndNullInput() {
        for (String invalid : List.of("", "   ", "UA703223130000026000999010090", "DE89370400440532013000")) {
            assertThatIllegalArgumentException().isThrownBy(() -> UkrainianIban.normalize(invalid));
        }
        assertThatIllegalArgumentException().isThrownBy(() -> UkrainianIban.normalize(null));
    }
}
