package ua.obs.payment.domain;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
/** Payment instruction. Monetary values are currency minor units; draft fields may be absent. */
public record PaymentData(PaymentType type, UUID sourceAccountId, UUID destinationAccountId,
        String documentNumber, LocalDate documentDate, LocalDate valueDate, Long amountMinor,
        String currency, String purpose, Party beneficiary, List<TaxInfo> taxes,
        Party actualPayer, Party actualBeneficiary, SwiftDetails swift, RegulatoryDetails regulatory, DomesticDetails domestic) {
    public PaymentData(PaymentType type, UUID sourceAccountId, UUID destinationAccountId, String documentNumber,
            LocalDate documentDate, LocalDate valueDate, Long amountMinor, String currency, String purpose,
            Party beneficiary, List<TaxInfo> taxes, Party actualPayer, Party actualBeneficiary, SwiftDetails swift,
            RegulatoryDetails regulatory) {
        this(type, sourceAccountId, destinationAccountId, documentNumber, documentDate, valueDate, amountMinor,
                currency, purpose, beneficiary, taxes, actualPayer, actualBeneficiary, swift, regulatory, null);
    }
    public PaymentData(PaymentType type, UUID sourceAccountId, UUID destinationAccountId, String documentNumber,
            LocalDate documentDate, LocalDate valueDate, Long amountMinor, String currency, String purpose,
            Party beneficiary, List<TaxInfo> taxes, Party actualPayer, Party actualBeneficiary, SwiftDetails swift) {
        this(type, sourceAccountId, destinationAccountId, documentNumber, documentDate, valueDate, amountMinor,
                currency, purpose, beneficiary, taxes, actualPayer, actualBeneficiary, swift, null);
    }
    /**
     * The same instruction with an alphabetic currency code. Limits, fraud history and totals compare codes as text, so
     * 980 and UAH must not differ. Only for content that is not signed yet: the currency is part of its hash.
     */
    public PaymentData withAlphabeticCurrency() {
        String alphabetic = PaymentRules.alphabeticCurrency(currency);
        return java.util.Objects.equals(alphabetic, currency) ? this : new PaymentData(type, sourceAccountId, destinationAccountId,
                documentNumber, documentDate, valueDate, amountMinor, alphabetic, purpose, beneficiary, taxes, actualPayer,
                actualBeneficiary, swift, regulatory, domestic);
    }
    public PaymentData { taxes = taxes == null ? List.of() : List.copyOf(taxes); }
}
