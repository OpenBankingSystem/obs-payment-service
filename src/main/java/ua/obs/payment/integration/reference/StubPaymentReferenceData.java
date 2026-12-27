package ua.obs.payment.integration.reference;

import java.time.LocalDate;
import java.util.Currency;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

/**
 * Used while no reference-data service address is configured. JDK Currency and Locale
 * provide baseline ISO identifiers and precision only; they are not authoritative
 * catalogs of currently active or permitted currencies, countries, or payment routes.
 * No bank, BIC, tax-code, operation-code, IBAN registry, or official rate is fabricated
 * by this stub.
 */
public final class StubPaymentReferenceData implements PaymentReferenceData {
    private static final Set<String> COUNTRIES = Set.of(Locale.getISOCountries());

    @Override
    public Optional<CurrencyDefinition> currency(String code) {
        if (code == null) return Optional.empty();
        if (code.matches("[0-9]{3}")) {
            return Currency.getAvailableCurrencies().stream()
                    .filter(value -> value.getDefaultFractionDigits() >= 0
                            && value.getNumericCodeAsString().equals(code))
                    .findFirst().map(StubPaymentReferenceData::definition);
        }
        if (!code.matches("[A-Z]{3}")) return Optional.empty();
        try {
            var value = Currency.getInstance(code);
            return value.getDefaultFractionDigits() < 0 ? Optional.empty() : Optional.of(definition(value));
        } catch (IllegalArgumentException exception) {
            return Optional.empty();
        }
    }

    @Override
    public boolean countryExists(String code) { return code != null && COUNTRIES.contains(code); }

    @Override
    public Optional<Integer> ibanLength(String country) { return Optional.empty(); }

    @Override
    public LookupStatus bankCode(String code) { return LookupStatus.UNAVAILABLE; }

    @Override
    public LookupStatus bic(String code) { return LookupStatus.UNAVAILABLE; }

    @Override
    public LookupStatus taxPaymentCode(String code) { return LookupStatus.UNAVAILABLE; }

    @Override
    public LookupStatus swiftOperationCode(String code) { return LookupStatus.UNAVAILABLE; }

    @Override
    public Optional<OfficialRate> officialRate(String alphaCurrency, LocalDate asOf) { return Optional.empty(); }

    @Override
    public boolean stub() { return true; }

    private static CurrencyDefinition definition(Currency value) {
        return new CurrencyDefinition(value.getCurrencyCode(), value.getNumericCodeAsString(), value.getDefaultFractionDigits());
    }
}
