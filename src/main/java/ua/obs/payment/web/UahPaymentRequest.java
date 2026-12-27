package ua.obs.payment.web;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import ua.obs.payment.application.PaymentValidationProblem;
import ua.obs.payment.domain.*;

/** Form amount is in hryvnias; persisted and signed amounts are integer kopecks. */
public record UahPaymentRequest(PaymentCategory category, UUID sourceAccountId, UUID destinationAccountId,
        LocalDate documentDate, String documentNumber, LocalDate valueDate, TransferPriority transferPriority,
        String currency, String currencyCode, BigDecimal amount, Party beneficiary, String purpose,
        Boolean vatIncluded, Integer vatRatePercent, List<TaxInfo> taxes) {

    public PaymentData data() {
        Long amountMinor = null;
        if (amount != null) {
            try { amountMinor = amount.movePointRight(2).longValueExact(); }
            catch (ArithmeticException exception) {
                throw new PaymentValidationProblem(List.of(new ValidationIssue("amount", "INVALID_PRECISION_OR_RANGE")));
            }
        }
        return new PaymentData(category == PaymentCategory.OWN_ACCOUNTS ? PaymentType.INTERNAL : PaymentType.DOMESTIC,
                sourceAccountId, destinationAccountId, documentNumber, documentDate, valueDate, amountMinor, currency,
                purpose, beneficiary, taxes, null, null, null, null,
                new DomesticDetails(category, transferPriority, currencyCode, vatIncluded, vatRatePercent, null));
    }
}
