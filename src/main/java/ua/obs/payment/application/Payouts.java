package ua.obs.payment.application;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import ua.obs.payment.domain.*;
import ua.obs.payment.integration.PaymentAccess;

/**
 * Pays many sole proprietors at once. Each act becomes an ordinary payment of one batch, so signatures, limits, sanctions and
 * the security decision are separate for every payment and one refused payment never stops the others.
 */
@Service
public class Payouts {
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("dd.MM.uuuu");
    private static final Set<String> REQUIRED = Set.of("taxid", "actnumber", "actdate"), KNOWN = Set.of("taxid", "contractnumber", "actnumber", "actdate", "amount", "purpose", "name");
    private final PaymentAccess access;
    private final Contractors contractors;
    private final PayoutStore store;
    private final PaymentReferenceChecks reference;
    private final PaymentCodec codec;
    public Payouts(PaymentAccess access, Contractors contractors, PayoutStore store, PaymentReferenceChecks reference, PaymentCodec codec) {
        this.access = access; this.contractors = contractors; this.store = store; this.reference = reference; this.codec = codec;
    }
    @ua.obs.payment.audit.AuditAttempt(action="PAYOUT_CREATED", operation="CREATE", resourceType="PAYMENT_BATCH")
    public PayoutReport create(PaymentActor actor, String key, PayoutOrder order, boolean dryRun) {
        write(actor);
        if (order == null) throw new PaymentProblem(400, "INVALID_REQUEST");
        return run(actor, key, order, Collections.nCopies(order.items().size(), null), List.of(), dryRun);
    }
    /** Lines name a contractor by the tax number; the contract number is needed only when there are several contracts. */
    @ua.obs.payment.audit.AuditAttempt(action="PAYOUT_CREATED", operation="CREATE", resourceType="PAYMENT_BATCH")
    public PayoutReport importFile(PaymentActor actor, String key, PayoutOrder head, byte[] content, boolean dryRun) {
        write(actor);
        var table = PaymentImports.table(content, REQUIRED, KNOWN, PaymentBatches.MAXIMUM_PAYMENTS);
        var known = contractors.byTaxId(actor, table.rows().stream().map(row -> row.get("taxid")).filter(Objects::nonNull).collect(Collectors.toSet()));
        var items = new ArrayList<PayoutOrder.Item>(); var problems = new ArrayList<List<ValidationIssue>>();
        for (var row : table.rows()) {
            var issues = new ArrayList<ValidationIssue>(); String taxId = row.get("taxid"), contract = row.get("contractnumber");
            var id = taxId == null ? null : known.get(contract == null ? taxId : taxId + "|" + contract);
            if (id == null) issues.add(new ValidationIssue("taxid", "CONTRACTOR_NOT_FOUND"));
            items.add(new PayoutOrder.Item(id, ImportedPayment.amount(row.get("amount"), 2, issues), row.get("actnumber"), ImportedPayment.date(row, "actdate", issues), row.get("purpose")));
            problems.add(issues);
        }
        return run(actor, key, new PayoutOrder(head.name(), head.sourceAccountId(), head.documentDate(), head.numberPrefix(), items), Collections.nCopies(items.size(), null), problems, dryRun);
    }
    /** New payments instead of rejected or cancelled ones, with the contractor's present requisites. They need new signatures and a new security decision. */
    @ua.obs.payment.audit.AuditAttempt(action="PAYOUT_CREATED", operation="CREATE", resourceType="PAYMENT_BATCH", resourceIndex=2)
    public PayoutReport reissue(PaymentActor actor, String key, UUID batchId, PayoutOrder head, List<UUID> paymentIds) {
        write(actor);
        if (head == null || paymentIds == null || paymentIds.isEmpty() || paymentIds.size() > PaymentBatches.MAXIMUM_PAYMENTS || paymentIds.stream().anyMatch(Objects::isNull) || Set.copyOf(paymentIds).size() != paymentIds.size())
            throw new PaymentProblem(400, "INVALID_BATCH_PAYMENTS");
        var items = store.replaced(actor, batchId, paymentIds);
        return run(actor, key, new PayoutOrder(head.name(), head.sourceAccountId(), head.documentDate(), head.numberPrefix(), items), paymentIds, List.of(), false);
    }
    public PayoutLinePage lines(PaymentActor actor, UUID batchId, PaymentState state, int page, int size) { read(actor); return store.lines(actor, batchId, state, page, size); }
    public Payout get(PaymentActor actor, UUID batchId) { read(actor); return store.get(actor, batchId); }

    private PayoutReport run(PaymentActor actor, String key, PayoutOrder order, List<UUID> replaces, List<List<ValidationIssue>> problems, boolean dryRun) {
        String title = PaymentBatches.name(order.name()), fingerprint = null;
        if (order.items().isEmpty() || order.items().size() > PaymentBatches.MAXIMUM_PAYMENTS || order.items().contains(null)) throw new PaymentProblem(400, "INVALID_BATCH_PAYMENTS");
        if (order.sourceAccountId() == null || order.documentDate() == null || order.numberPrefix() == null || !order.numberPrefix().matches("[\\p{L}\\p{N}_-]{1,30}")) throw new PaymentProblem(400, "INVALID_PAYOUT");
        if (!dryRun) {
            PaymentRequests.requireKey(key);
            fingerprint = codec.hash(List.of("PAYOUT", codec.json(order), codec.json(replaces)));
            var repeated = store.repeated(actor, key, fingerprint);
            if (repeated.isPresent()) return repeated.get();
        }
        var known = contractors.details(actor, order.items().stream().map(PayoutOrder.Item::contractorId).filter(Objects::nonNull).collect(Collectors.toSet()));
        var lines = new ArrayList<PayoutStore.Line>();
        for (int i = 0; i < order.items().size(); i++) lines.add(line(order, i + 1, known, replaces.get(i), problems.isEmpty() ? List.of() : problems.get(i)));
        return store.save(actor, key, fingerprint, title, order.documentDate(), lines, dryRun);
    }
    private PayoutStore.Line line(PayoutOrder order, int position, Map<UUID, ContractorDetails> known, UUID replaces, List<ValidationIssue> found) {
        var item = order.items().get(position - 1); var issues = new ArrayList<>(found); List<ValidationIssue> warnings = List.of();
        var contractor = item.contractorId() == null ? null : known.get(item.contractorId());
        if (contractor == null && found.isEmpty()) issues.add(new ValidationIssue("contractorId", "CONTRACTOR_NOT_FOUND"));
        String act = item.actNumber() == null ? null : item.actNumber().strip();
        if (act == null || act.isEmpty()) issues.add(new ValidationIssue("actNumber", "REQUIRED"));
        else if (act.length() > 50 || act.codePoints().anyMatch(Character::isISOControl)) issues.add(new ValidationIssue("actNumber", "INVALID"));
        if (item.actDate() == null) { if (found.stream().noneMatch(issue -> issue.field().equals("actdate"))) issues.add(new ValidationIssue("actDate", "REQUIRED")); }
        else if (contractor != null && item.actDate().isBefore(contractor.contractDate())) issues.add(new ValidationIssue("actDate", "BEFORE_CONTRACT"));
        // An unreadable amount must not silently become the contract's default.
        boolean unreadable = found.stream().anyMatch(issue -> issue.field().equals("amount"));
        Long amount = item.amountMinor() != null || unreadable ? item.amountMinor() : contractor == null ? null : contractor.defaultAmountMinor();
        if (amount == null && !unreadable && contractor != null) issues.add(new ValidationIssue("amountMinor", "REQUIRED"));
        if (amount != null && amount <= 0) issues.add(new ValidationIssue("amountMinor", "MUST_BE_POSITIVE"));
        PaymentData data = null;
        if (issues.isEmpty()) {
            data = payment(order, position, contractor, amount, act, item.actDate(), item.purpose());
            issues.addAll(PaymentRules.validate(data, true));
            if (issues.isEmpty()) { var checked = reference.check(data); issues.addAll(checked.issues()); warnings = checked.warnings(); }
        }
        return new PayoutStore.Line(position, item.contractorId(), contractor == null ? null : contractor.name(), amount, act, item.actDate(), replaces, data, issues, warnings);
    }
    static PaymentData payment(PayoutOrder order, int position, ContractorDetails contractor, long amount, String act, LocalDate actDate, String purpose) {
        int rate = contractor.vatRatePercent() == null ? 0 : contractor.vatRatePercent(); long vat = rate == 0 ? 0 : IncludedVat.amount(amount, rate);
        String text = purpose != null && !purpose.isBlank() ? purpose.strip() : "Оплата за " + contractor.service() + " згідно з договором № " + contractor.contractNumber() + " від " + DAY.format(contractor.contractDate())
                + ", акт № " + act + " від " + DAY.format(actDate) + (rate == 0 ? ". Без ПДВ" : ", у т.ч. ПДВ " + rate + "% - " + java.math.BigDecimal.valueOf(vat, 2).toPlainString().replace('.', ',') + " грн");
        return new PaymentData(PaymentType.DOMESTIC, order.sourceAccountId(), null, order.numberPrefix() + "-" + position, order.documentDate(), order.documentDate(), amount, "UAH", text,
                Contractors.requisites(contractor).beneficiary(), List.of(), null, null, null, null,
                new DomesticDetails(PaymentCategory.COUNTERPARTY, TransferPriority.STANDARD, "980", rate > 0, rate, vat));
    }
    private void read(PaymentActor actor) { PaymentAccessPolicy.require(access, actor, "PAYMENTS_READ", "READ", null); }
    private void write(PaymentActor actor) { PaymentAccessPolicy.require(access, actor, "PAYMENTS_CREATE", "CREATE", null); }
}
