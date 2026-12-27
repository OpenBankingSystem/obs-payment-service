package ua.obs.payment.domain;
import java.util.List;
import java.util.UUID;
/** Either every line became a draft, or batchId is empty and nothing was created. Rows follow the order of the request. */
public record PayoutReport(boolean dryRun, UUID batchId, long totalMinor, int newRecipients, List<Row> rows) {
    public record Row(int position, UUID contractorId, String contractorName, Long amountMinor, UUID paymentId, List<ValidationIssue> issues, List<ValidationIssue> warnings) {}
}
