package ua.obs.payment.application;

import java.time.LocalDate;
import java.util.*;
import java.util.stream.Collectors;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ua.obs.payment.domain.*;
import ua.obs.payment.persistence.*;

/** Database part of payouts. Permissions and answers of other services are checked before. */
@Service
@Transactional
class PayoutStore {
    record Line(int position, UUID contractorId, String contractorName, Long amountMinor, String actNumber, LocalDate actDate, UUID replaces, PaymentData data,
            List<ValidationIssue> issues, List<ValidationIssue> warnings) {}
    private final PayoutItemRepository items;
    private final PaymentRepository payments;
    private final PaymentBatchRepository entities;
    private final PaymentBatches batches;
    private final PaymentCodec codec;
    private final RequestLocks locks;
    PayoutStore(PayoutItemRepository items, PaymentRepository payments, PaymentBatchRepository entities, PaymentBatches batches, PaymentCodec codec, RequestLocks locks) {
        this.items = items; this.payments = payments; this.entities = entities; this.batches = batches; this.codec = codec; this.locks = locks;
    }
    @Transactional(readOnly = true)
    public Optional<PayoutReport> repeated(PaymentActor actor, String key, String fingerprint) { return batches.repeated(actor, key, fingerprint).map(batch -> codec.payout(batch.getReport())); }

    /** All or nothing: a register with one wrong line would otherwise be paid in part without anybody noticing. */
    public PayoutReport save(PaymentActor actor, String key, String fingerprint, String name, LocalDate date, List<Line> lines, boolean dryRun) {
        if (!dryRun) {
            var repeated = batches.claim(actor, key, fingerprint);
            if (repeated.isPresent()) return codec.payout(repeated.get().getReport());
        }
        // Two registers prepared at the same time must not both take the same act.
        locks.lock("payouts:" + actor.clientId());
        duplicates(actor, date, lines);
        var accounts = lines.stream().filter(line -> line.data() != null).map(line -> line.data().beneficiary().account()).collect(Collectors.toSet());
        int fresh = fresh(actor.clientId(), accounts); long total = lines.stream().filter(line -> line.amountMinor() != null && line.amountMinor() > 0).mapToLong(Line::amountMinor).reduce(0, Math::addExact);
        if (dryRun || lines.stream().anyMatch(line -> !line.issues().isEmpty())) return report(dryRun, null, total, fresh, lines, null);
        var created = batches.createPayout(actor, key, fingerprint, name, lines.stream().map(Line::data).toList());
        UUID batch = created.batch().getId(); var entries = new ArrayList<PayoutItemEntity>();
        for (var line : lines) entries.add(new PayoutItemEntity(created.payments().get(line.position() - 1), batch, actor.clientId(), line.position(), line.contractorId(), line.contractorName(),
                line.actNumber(), line.actDate(), line.replaces()));
        items.saveAllAndFlush(entries);
        var report = report(false, batch, total, fresh, lines, created.payments());
        created.batch().report(codec.json(report));
        return report;
    }
    private void duplicates(PaymentActor actor, LocalDate date, List<Line> lines) {
        var complete = lines.stream().filter(line -> line.data() != null).toList();
        if (complete.isEmpty()) return;
        var taken = items.settling(complete.stream().map(Line::contractorId).collect(Collectors.toSet()), complete.stream().map(Line::actNumber).collect(Collectors.toSet())).stream()
                .map(item -> act(item.getContractorId(), item.getActNumber(), item.getActDate())).collect(Collectors.toCollection(HashSet::new));
        var numbers = batches.usedNumbers(actor, complete.stream().map(line -> line.data().documentNumber()).collect(Collectors.toSet()));
        var replaced = complete.stream().map(Line::replaces).filter(Objects::nonNull).collect(Collectors.toSet());
        var gone = replaced.isEmpty() ? Set.<UUID>of() : items.findByReplacesIn(replaced).stream().map(PayoutItemEntity::getReplaces).collect(Collectors.toSet());
        for (var line : complete) {
            if (!taken.add(act(line.contractorId(), line.actNumber(), line.actDate()))) line.issues().add(new ValidationIssue("actNumber", "ACT_ALREADY_PAID"));
            if (numbers.contains(line.data().documentNumber() + "|" + date)) line.issues().add(new ValidationIssue("numberPrefix", "DOCUMENT_NUMBER_ALREADY_USED"));
            if (line.replaces() != null && gone.contains(line.replaces())) line.issues().add(new ValidationIssue("paymentIds", "ALREADY_REISSUED"));
        }
    }
    private static String act(UUID contractor, String number, LocalDate date) { return contractor + "|" + date + "|" + number; }
    private int fresh(UUID clientId, Set<String> accounts) { return accounts.isEmpty() ? 0 : accounts.size() - items.paidBefore(clientId, accounts).size(); }
    private static PayoutReport report(boolean dryRun, UUID batch, long total, int fresh, List<Line> lines, List<UUID> created) {
        return new PayoutReport(dryRun, batch, total, fresh, lines.stream().map(line -> new PayoutReport.Row(line.position(), line.contractorId(), line.contractorName(), line.amountMinor(),
                created == null ? null : created.get(line.position() - 1), List.copyOf(line.issues()), line.warnings())).toList());
    }

    /** Lines to pay again, in the order of the request; only payments whose money certainly did not leave. */
    @Transactional(readOnly = true)
    public List<PayoutOrder.Item> replaced(PaymentActor actor, UUID batchId, List<UUID> paymentIds) {
        found(actor, batchId);
        var known = items.findAllById(paymentIds).stream().filter(item -> item.getBatchId().equals(batchId)).collect(Collectors.toMap(PayoutItemEntity::getId, item -> item));
        if (known.size() != paymentIds.size()) throw new PaymentProblem(404, "PAYMENT_NOT_FOUND");
        var state = payments.findAllById(paymentIds).stream().collect(Collectors.toMap(PaymentEntity::getId, payment -> payment));
        return paymentIds.stream().map(id -> {
            var item = known.get(id); var payment = state.get(id);
            if (!returned(payment.getState())) throw new PaymentProblem(409, "INVALID_PAYMENT_STATE");
            return new PayoutOrder.Item(item.getContractorId(), codec.data(payment.getInstruction()).amountMinor(), item.getActNumber(), item.getActDate(), null);
        }).toList();
    }
    @Transactional(readOnly = true)
    public Payout get(PaymentActor actor, UUID batchId) {
        found(actor, batchId);
        return new Payout(batches.get(actor, batchId), fresh(actor.clientId(), Set.copyOf(items.accounts(batchId))));
    }
    @Transactional(readOnly = true)
    public PayoutLinePage lines(PaymentActor actor, UUID batchId, PaymentState state, int page, int size) {
        if (page < 0 || page > 10_000 || size < 1 || size > 100) throw new PaymentProblem(400, "INVALID_PAGE");
        found(actor, batchId);
        var part = items.lines(batchId, state, PageRequest.of(page, size)); var ids = part.stream().map(PayoutItemEntity::getId).toList();
        var byId = payments.findAllById(ids).stream().collect(Collectors.toMap(PaymentEntity::getId, payment -> payment));
        var next = ids.isEmpty() ? Map.<UUID, UUID>of() : items.findByReplacesIn(ids).stream().collect(Collectors.toMap(PayoutItemEntity::getReplaces, PayoutItemEntity::getId));
        return new PayoutLinePage(part.stream().map(item -> {
            var payment = byId.get(item.getId()); var data = codec.data(payment.getInstruction()); var replacement = next.get(item.getId());
            return new PayoutLine(item.getPosition(), item.getId(), payment.getRevision(), item.getContractorId(), item.getContractorName(), data.documentNumber(), data.amountMinor(), item.getActNumber(), item.getActDate(),
                    payment.getState(), payment.getFailureCode(), item.getReplaces(), replacement, replacement == null && returned(payment.getState()));
        }).toList(), page, size, part.hasNext());
    }
    private static boolean returned(PaymentState state) { return state == PaymentState.REJECTED || state == PaymentState.CANCELLED; }
    private void found(PaymentActor actor, UUID batchId) {
        if (entities.findByIdAndClientId(batchId, actor.clientId()).filter(batch -> batch.getSource() == BatchSource.PAYOUT).isEmpty()) throw new PaymentProblem(404, "PAYOUT_NOT_FOUND");
    }
}
