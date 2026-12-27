package ua.obs.payment.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigInteger;
import org.junit.jupiter.api.Test;

public class ContractorDetailsTest {
    /** Completes nine digits with the check digit. */
    public static String taxId(int nine) {
        for (int digit = 0; digit < 10; digit++) if (ContractorDetails.validTaxId(nine + "" + digit)) return nine + "" + digit;
        throw new IllegalStateException();
    }
    public static String iban(int number) {
        String account = "322313" + String.format("%019d", 26_000_000_000L + number);
        int check = 98 - new BigInteger(account + "301000").mod(BigInteger.valueOf(97)).intValue();
        return "UA" + String.format("%02d", check) + account;
    }

    @Test void taxNumberNeedsTenDigitsAndItsCheckDigit() {
        // Hand-calculated: -1*1+5*2+7*3+9*4+4*5+6*6+10*7+5*8+7*9 = 295, 295 mod 11 = 9.
        assertThat(ContractorDetails.validTaxId("1234567899")).isTrue();
        assertThat(ContractorDetails.validTaxId("1234567890")).isFalse();
        assertThat(ContractorDetails.validTaxId("12345678")).isFalse();
        assertThat(ContractorDetails.validTaxId(null)).isFalse();
        assertThat(UkrainianIban.isValid(iban(1))).isTrue();
    }
}
