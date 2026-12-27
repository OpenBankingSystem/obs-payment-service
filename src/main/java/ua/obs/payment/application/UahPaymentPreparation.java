package ua.obs.payment.application;

import java.util.ArrayList;
import ua.obs.payment.domain.*;
import ua.obs.payment.integration.PaymentAccess;

/** Resolves form defaults inside the idempotent transaction, before fixing the instruction. */
public final class UahPaymentPreparation {
    private UahPaymentPreparation() {}

    public static PaymentData prepare(PaymentAccess access, PaymentActor actor, PaymentData data) {
        if (data == null || data.domestic() == null) throw invalid("domestic", "REQUIRED");
        var details = data.domestic();
        var preliminary = new ArrayList<>(PaymentRules.validate(data, false));
        if (details.category() == null) preliminary.add(new ValidationIssue("domestic.category", "REQUIRED"));
        if (!preliminary.isEmpty()) {
            // Formatted recipient IBANs are normalized below; all other structural errors remain errors.
            preliminary.removeIf(issue -> issue.field().equals("beneficiary.account") || issue.field().equals("beneficiary.bankCode"));
            if (!preliminary.isEmpty()) throw new PaymentValidationProblem(preliminary);
        }
        var beneficiary = data.beneficiary();
        if (details.category() == PaymentCategory.OWN_ACCOUNTS && data.destinationAccountId() != null) {
            var destination = access.readAccount(actor, data.destinationAccountId());
            if (destination == null || !UkrainianIban.isValid(destination.iban()) || destination.name() == null || destination.name().isBlank())
                throw new PaymentProblem(503, "INVALID_ACCOUNT_RESPONSE");
            if (beneficiary != null && beneficiary.account() != null && !iban(beneficiary.account()).equals(destination.iban()))
                throw invalid("beneficiary.account", "DESTINATION_IBAN_MISMATCH");
            beneficiary = new Party(destination.iban(), destination.name(), null,
                    UkrainianIban.bankCode(destination.iban()), null, "UA", null);
        } else if (beneficiary != null && beneficiary.account() != null) {
            var iban = iban(beneficiary.account());
            var bankCode = beneficiary.bankCode() == null ? UkrainianIban.bankCode(iban) : beneficiary.bankCode();
            beneficiary = new Party(iban, beneficiary.name(), beneficiary.taxId(), bankCode, beneficiary.bankName(),
                    beneficiary.country(), beneficiary.address(), beneficiary.type(), beneficiary.identificationScheme(), beneficiary.structuredAddress());
        }
        Long vatAmount = details.vatAmountMinor();
        if (Boolean.TRUE.equals(details.vatIncluded()) && data.amountMinor() != null && data.amountMinor() > 0
                && details.vatRatePercent() != null && details.vatRatePercent() >= 0 && details.vatRatePercent() <= 100) {
            var calculated = IncludedVat.amount(data.amountMinor(), details.vatRatePercent());
            if (vatAmount != null && vatAmount != calculated) throw invalid("domestic.vatAmountMinor", "VAT_AMOUNT_MISMATCH");
            vatAmount = calculated;
        } else if (Boolean.FALSE.equals(details.vatIncluded()) && vatAmount == null) vatAmount = 0L;
        return new PaymentData(data.type(), data.sourceAccountId(), data.destinationAccountId(), data.documentNumber(),
                data.documentDate(), data.valueDate() == null ? data.documentDate() : data.valueDate(), data.amountMinor(),
                data.currency(), data.purpose(), beneficiary, data.taxes(), data.actualPayer(), data.actualBeneficiary(), data.swift(), data.regulatory(),
                new DomesticDetails(details.category(), details.transferPriority(), details.currencyCode(), details.vatIncluded(), details.vatRatePercent(), vatAmount));
    }

    private static String iban(String value) {
        try { return UkrainianIban.normalize(value); }
        catch (IllegalArgumentException exception) { throw invalid("beneficiary.account", "INVALID_UA_IBAN"); }
    }
    private static PaymentValidationProblem invalid(String field, String code) {
        return new PaymentValidationProblem(java.util.List.of(new ValidationIssue(field, code)));
    }
}
