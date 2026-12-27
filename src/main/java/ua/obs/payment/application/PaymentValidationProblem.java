package ua.obs.payment.application;
import java.util.List;
import ua.obs.payment.domain.*;
public class PaymentValidationProblem extends PaymentProblem {
    private final List<ValidationIssue> issues;
    public PaymentValidationProblem(List<ValidationIssue> issues) { super(422, "PAYMENT_INVALID"); this.issues = List.copyOf(issues); }
    public List<ValidationIssue> issues() { return issues; }
}
