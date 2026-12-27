package ua.obs.payment.application;

import java.util.*;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import ua.obs.payment.domain.*;
import ua.obs.payment.integration.PaymentAccess;
import ua.obs.payment.integration.PaymentAccount;

/** Reads the whole file and asks other services first; only the resulting drafts are written in one transaction. */
@Service
public class PaymentImports {
    static final int MAXIMUM_BYTES = 2 * 1024 * 1024;
    private final PaymentAccess access;
    private final PaymentReferenceChecks reference;
    private final PaymentBatches batches;
    private final PaymentCodec codec;
    public PaymentImports(PaymentAccess access, PaymentReferenceChecks reference, PaymentBatches batches, PaymentCodec codec) {
        this.access = access; this.reference = reference; this.batches = batches; this.codec = codec;
    }
    /** A missing column is an error, and so is an unknown one: a misspelt optional column would silently lose data. */
    static CsvTable table(byte[] content, Set<String> required, Set<String> known, int maximumRows) {
        if (content == null || content.length == 0) throw new PaymentProblem(400, "IMPORT_FILE_EMPTY");
        if (content.length > MAXIMUM_BYTES) throw new PaymentProblem(413, "IMPORT_FILE_TOO_LARGE");
        var table = CsvTable.read(content, maximumRows); var issues = new ArrayList<ValidationIssue>();
        required.stream().sorted().filter(column -> !table.columns().contains(column)).forEach(column -> issues.add(new ValidationIssue(column, "COLUMN_REQUIRED")));
        table.columns().stream().filter(column -> !known.contains(column)).forEach(column -> issues.add(new ValidationIssue(column.length() > 64 ? column.substring(0, 64) : column, "UNKNOWN_COLUMN")));
        if (!issues.isEmpty()) throw new PaymentValidationProblem(issues);
        return table;
    }
    /** Invalid lines are skipped and reported, valid ones become drafts of one batch. */
    @ua.obs.payment.audit.AuditAttempt(action="PAYMENT_BATCH_CREATED", operation="CREATE", resourceType="PAYMENT_BATCH")
    public PaymentImport run(PaymentActor actor, String key, PaymentType type, String name, boolean dryRun, byte[] content) {
        PaymentAccessPolicy.require(access, actor, "PAYMENTS_CREATE", "CREATE", null);
        if (type == null || !ImportedPayment.REQUIRED.containsKey(type)) throw new PaymentProblem(400, "UNSUPPORTED_IMPORT_TYPE");
        if (content == null || content.length == 0) throw new PaymentProblem(400, "IMPORT_FILE_EMPTY");
        String fingerprint = null, title = PaymentBatches.name(name);
        if (!dryRun) {
            PaymentRequests.requireKey(key);
            fingerprint = codec.hash(List.of("IMPORT", type.name(), title, Base64.getEncoder().encodeToString(content)));
            var repeated = batches.repeated(actor, key, fingerprint);
            if (repeated.isPresent()) return codec.imported(repeated.get().getReport());
        }
        var table = table(content, Set.copyOf(ImportedPayment.REQUIRED.get(type)), ImportedPayment.KNOWN, PaymentBatches.MAXIMUM_PAYMENTS);
        var accounts = new HashMap<String, PaymentAccount>();
        for (var account : access.accounts(actor)) if (account.iban() != null) accounts.put(ImportedPayment.code(account.iban()) + ":" + account.currency(), account);
        var recipients = table.rows().stream().map(row -> ImportedPayment.code(row.get("payeeaccount"))).filter(Objects::nonNull).collect(Collectors.toSet());
        var directory = batches.recipients(actor, type, recipients);
        var used = batches.usedNumbers(actor, table.rows().stream().map(row -> row.get("documentno")).filter(Objects::nonNull).collect(Collectors.toSet()));
        var rows = new ArrayList<PaymentImport.Row>(); var valid = new ArrayList<PaymentData>(); var numbers = new HashSet<String>();
        for (var line : table.rows()) {
            String number = line.get("documentno");
            var payment = new ImportedPayment(type, line, accounts, account -> directory.getOrDefault(account, List.of()));
            var issues = new ArrayList<>(payment.issues); List<ValidationIssue> warnings = List.of();
            if (issues.isEmpty()) { var checked = reference.check(payment.data); issues.addAll(checked.issues()); warnings = checked.warnings(); }
            PaymentImport.Status status;
            if (!issues.isEmpty()) status = PaymentImport.Status.INVALID;
            // The same number on the same day is the usual sign of a file that was already imported.
            else if (!numbers.add(number) || used.contains(number + "|" + payment.data.documentDate())) {
                status = PaymentImport.Status.DUPLICATE; issues.add(new ValidationIssue("documentno", "DOCUMENT_NUMBER_ALREADY_USED"));
            } else { status = PaymentImport.Status.VALID; valid.add(payment.data); }
            rows.add(new PaymentImport.Row(line.line(), number != null && number.length() > 64 ? number.substring(0, 64) : number, status, null, List.copyOf(issues), warnings));
        }
        if (dryRun || valid.isEmpty()) return PaymentImport.of(dryRun, null, rows);
        return batches.createImported(actor, key, fingerprint, title, valid, rows);
    }
}
