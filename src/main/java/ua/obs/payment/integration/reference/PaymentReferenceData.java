package ua.obs.payment.integration.reference;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Optional;

/**
 * Boundary of the reference data service. Unavailable authoritative lookups must remain
 * distinguishable from missing entries.
 */
public interface PaymentReferenceData {
    record CurrencyDefinition(String alphaCode, String numericCode, int minorUnits) { }
    record OfficialRate(String currency, LocalDate asOf, BigDecimal uahPerUnit) { }

    enum LookupStatus { FOUND, NOT_FOUND, UNAVAILABLE }

    Optional<CurrencyDefinition> currency(String code);
    boolean countryExists(String code);
    Optional<Integer> ibanLength(String country);
    LookupStatus bankCode(String code);
    LookupStatus bic(String code);
    LookupStatus taxPaymentCode(String code);
    LookupStatus swiftOperationCode(String code);
    Optional<OfficialRate> officialRate(String alphaCurrency, LocalDate asOf);
    /** FOUND: the bank does not work on this day. */
    default LookupStatus nonWorkingDay(LocalDate day) { return LookupStatus.UNAVAILABLE; }
    boolean stub();
}
