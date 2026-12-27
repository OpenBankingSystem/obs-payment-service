package ua.obs.payment.domain;
import java.util.List;
import java.util.UUID;
/** Result for every line of the file. batchId is null for a dry run and when no line could be imported. */
public record PaymentImport(boolean dryRun, UUID batchId, int total, int imported, int invalid, int duplicates, List<Row> rows) {
    /** VALID appears only in a dry run, IMPORTED only in a real one. */
    public enum Status { VALID, IMPORTED, INVALID, DUPLICATE }
    public record Row(int line, String documentNumber, Status status, UUID paymentId, List<ValidationIssue> issues, List<ValidationIssue> warnings) {}
    public static PaymentImport of(boolean dryRun, UUID batchId, List<Row> rows) {
        return new PaymentImport(dryRun, batchId, rows.size(), count(rows, dryRun ? Status.VALID : Status.IMPORTED), count(rows, Status.INVALID), count(rows, Status.DUPLICATE), rows);
    }
    private static int count(List<Row> rows, Status status) { return (int) rows.stream().filter(row -> row.status() == status).count(); }
}
