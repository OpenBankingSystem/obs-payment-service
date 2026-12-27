package ua.obs.payment.application;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import ua.obs.payment.domain.*;
import ua.obs.payment.integration.reference.PaymentReferenceData;
import ua.obs.payment.integration.reference.PaymentReferenceData.LookupStatus;

/**
 * Compares a structurally valid instruction with the shared directories. A code missing from a loaded directory is an error;
 * a directory that cannot answer only adds a NOT_VERIFIED warning, because the bank checks the instruction again.
 */
@Component
public class PaymentReferenceChecks {
    public record Result(List<ValidationIssue> issues, List<ValidationIssue> warnings, RegulatoryAssessment assessment) { }
    private final PaymentReferenceData reference;
    private final BigDecimal threshold;
    private final Clock clock;

    public PaymentReferenceChecks(PaymentReferenceData reference, Clock clock,
            @Value("${payment.reference.threshold-uah:400000}") BigDecimal threshold) {
        if (threshold.signum() <= 0) throw new IllegalArgumentException("payment.reference.threshold-uah must be positive");
        this.reference = reference; this.clock = clock; this.threshold = threshold;
    }

    public Result check(PaymentData data) {
        var issues = new ArrayList<ValidationIssue>();
        var warnings = new ArrayList<ValidationIssue>();
        var party = data.beneficiary();
        if (data.type() == PaymentType.SWIFT) {
            var swift = data.swift();
            verify(issues, warnings, "swift.operationCode", reference.swiftOperationCode(swift.operationCode()), "UNKNOWN_OPERATION_CODE");
            foreignBank(issues, warnings, party, swift.beneficiaryBic(), swift.correspondents());
        } else if (data.type() != PaymentType.INTERNAL) {
            verify(issues, warnings, "beneficiary.bankCode", reference.bankCode(party.bankCode()), "BANK_NOT_OPERATING");
        }
        for (int i = 0; i < data.taxes().size(); i++) if (data.taxes().get(i).code() != null)
            verify(issues, warnings, "taxes[" + i + "].code", reference.taxPaymentCode(data.taxes().get(i).code()), "UNKNOWN_TAX_CODE");
        return new Result(List.copyOf(issues), List.copyOf(warnings), assess(data));
    }

    /** Only what a payment to this recipient would check about the recipient. */
    public Result beneficiary(BeneficiaryDetails details) {
        var issues = new ArrayList<ValidationIssue>(); var warnings = new ArrayList<ValidationIssue>();
        if (details.type() == PaymentType.SWIFT) foreignBank(issues, warnings, details.beneficiary(), details.swift().beneficiaryBic(), details.swift().correspondents());
        else verify(issues, warnings, "beneficiary.bankCode", reference.bankCode(details.beneficiary().bankCode()), "BANK_NOT_OPERATING");
        return new Result(List.copyOf(issues), List.copyOf(warnings), null);
    }

    private void foreignBank(List<ValidationIssue> issues, List<ValidationIssue> warnings, Party party, String bic, List<Correspondent> correspondents) {
        verify(issues, warnings, "swift.beneficiaryBic", reference.bic(bic), "UNKNOWN_BIC");
        for (int i = 0; i < correspondents.size(); i++)
            verify(issues, warnings, "swift.correspondents[" + i + "].bic", reference.bic(correspondents.get(i).bic()), "UNKNOWN_BIC");
        var country = bic.substring(4, 6);
        if (party.account().matches(country + "[0-9]{2}[A-Z0-9]{11,30}") && reference.ibanLength(country).filter(length -> length != party.account().length()).isPresent())
            issues.add(new ValidationIssue("beneficiary.account", "INVALID_IBAN_LENGTH"));
    }

    private static void verify(List<ValidationIssue> issues, List<ValidationIssue> warnings, String field, LookupStatus status, String code) {
        switch (status) {
            case FOUND -> { }
            case NOT_FOUND -> issues.add(new ValidationIssue(field, code));
            case UNAVAILABLE -> warnings.add(new ValidationIssue(field, "NOT_VERIFIED"));
        }
    }

    /** Unknown parts stay null: neither the rate nor the need for currency supervision is ever guessed. */
    private RegulatoryAssessment assess(PaymentData data) {
        var currency = reference.currency(data.currency()).orElse(null);
        if (currency == null) return new RegulatoryAssessment(null, null, null, reference.stub());
        boolean national = "UAH".equals(currency.alphaCode());
        var rate = national ? BigDecimal.ONE : reference.officialRate(currency.alphaCode(), LocalDate.now(clock.withZone(ZoneId.of("Europe/Kyiv"))))
                .map(PaymentReferenceData.OfficialRate::uahPerUnit).orElse(null);
        if (rate == null) return new RegulatoryAssessment(null, null, null, reference.stub());
        var equivalent = BigDecimal.valueOf(data.amountMinor(), currency.minorUnits()).multiply(rate).stripTrailingZeros();
        boolean reached = equivalent.compareTo(threshold) >= 0;
        Boolean supervision = null;
        if (data.type() != PaymentType.SWIFT || !reached) supervision = false;
        else if (data.regulatory() != null && data.regulatory().foreignTrade() != null) supervision = true;
        return new RegulatoryAssessment(equivalent.toPlainString(), reached, supervision, reference.stub());
    }
}
