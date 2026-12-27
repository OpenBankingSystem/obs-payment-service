package ua.obs.payment.application;

import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Service;
import ua.obs.payment.domain.*;
import ua.obs.payment.integration.PaymentAccess;

/** Validates payment content and account policy without loading or locking a payment. */
@Service
public class PaymentValidation {
    private final PaymentAccess access;

    private final PaymentReferenceChecks reference;

    public PaymentValidation(PaymentAccess access, PaymentReferenceChecks reference) { this.access = access; this.reference = reference; }

    public ValidationResult validate(PaymentActor actor, PaymentData data) {
        var issues = new ArrayList<>(PaymentRules.validate(data, true));
        if (!issues.isEmpty()) return new ValidationResult(false, List.copyOf(issues), null, null);
        var checked = access.checkAccounts(actor, data);
        var referenced = reference.check(data);
        issues.addAll(referenced.issues());
        if (!checked.allowed()) issues.add(new ValidationIssue("sourceAccountId",
                PaymentErrorCodes.safeCode(checked.code(), "ACCOUNT_CHECK_FAILED")));
        return new ValidationResult(issues.isEmpty(), List.copyOf(issues), checked.accountRevision(), checked.policyRevision(),
                referenced.warnings(), referenced.assessment());
    }

    public void requireValid(PaymentActor actor, PaymentData data) {
        var result = validate(actor, data);
        if (!result.valid()) throw new PaymentValidationProblem(result.issues());
    }

    public void requireStructural(PaymentData data) {
        var issues = PaymentRules.validate(data, false);
        if (!issues.isEmpty()) throw new PaymentValidationProblem(issues);
    }
}
