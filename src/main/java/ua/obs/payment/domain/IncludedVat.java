package ua.obs.payment.domain;

import java.math.BigInteger;

public final class IncludedVat {
    private IncludedVat() {}

    /** Gross amount includes VAT. Round half up to a kopeck without floating point or overflow. */
    public static long amount(long grossMinor, int ratePercent) {
        if (grossMinor <= 0 || ratePercent < 0 || ratePercent > 100) throw new IllegalArgumentException("Invalid VAT input");
        var denominator = BigInteger.valueOf(100L + ratePercent);
        var quotient = BigInteger.valueOf(grossMinor).multiply(BigInteger.valueOf(ratePercent)).divideAndRemainder(denominator);
        return quotient[0].add(quotient[1].multiply(BigInteger.TWO).compareTo(denominator) >= 0 ? BigInteger.ONE : BigInteger.ZERO).longValueExact();
    }
}
