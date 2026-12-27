package ua.obs.payment.domain;
import java.util.List;
public record ValidationResult(boolean valid, List<ValidationIssue> issues, Long accountRevision, Long policyRevision,
        List<ValidationIssue> warnings, RegulatoryAssessment regulatoryAssessment) {
    public ValidationResult { issues = List.copyOf(issues); warnings = warnings == null ? List.of() : List.copyOf(warnings); }
    public ValidationResult(boolean valid, List<ValidationIssue> issues, Long accountRevision, Long policyRevision) {
        this(valid, issues, accountRevision, policyRevision, List.of(), null);
    }
}
