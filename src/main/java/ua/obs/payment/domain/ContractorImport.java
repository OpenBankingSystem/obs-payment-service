package ua.obs.payment.domain;
import java.util.List;
import java.util.UUID;
/** DUPLICATE lines repeat a contract that is already saved; they change nothing. */
public record ContractorImport(boolean dryRun, List<Row> rows) {
    public enum Status { VALID, IMPORTED, INVALID, DUPLICATE }
    public record Row(int line, String name, Status status, UUID contractorId, List<ValidationIssue> issues, List<ValidationIssue> warnings) {}
}
