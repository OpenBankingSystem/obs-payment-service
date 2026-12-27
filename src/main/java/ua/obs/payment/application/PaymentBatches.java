package ua.obs.payment.application;

import java.time.Clock;
import java.util.*;
import java.util.stream.Collectors;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ua.obs.payment.domain.*;
import ua.obs.payment.integration.PaymentAccess;
import ua.obs.payment.persistence.*;

/** Groups payments for common steps. A payment belongs to at most one batch and stays an ordinary payment. */
@Service
@Transactional
public class PaymentBatches {
    public static final int MAXIMUM_PAYMENTS = 500;
    private final PaymentBatchRepository batches;
    private final BatchItemRepository items;
    private final PaymentRepository payments;
    private final BeneficiaryRepository beneficiaries;
    private final PaymentOperations operations;
    private final PaymentAccess access;
    private final PaymentCodec codec;
    private final RequestLocks locks;
    private final Clock clock;
    private final ua.obs.payment.audit.ServiceAudit auditEvents;
    public PaymentBatches(PaymentBatchRepository batches, BatchItemRepository items, PaymentRepository payments, BeneficiaryRepository beneficiaries, PaymentOperations operations,
            PaymentAccess access, PaymentCodec codec, RequestLocks locks, Clock clock, ua.obs.payment.audit.ServiceAudit auditEvents) {
        this.batches = batches; this.items = items; this.payments = payments; this.beneficiaries = beneficiaries; this.operations = operations;
        this.access = access; this.codec = codec; this.locks = locks; this.clock = clock; this.auditEvents = auditEvents;
    }
    @ua.obs.payment.audit.AuditAttempt(action="PAYMENT_BATCH_CREATED", operation="CREATE", resourceType="PAYMENT_BATCH")
    public PaymentBatch create(PaymentActor actor, String key, String name, List<UUID> paymentIds) {
        PaymentAccessPolicy.require(access, actor, "PAYMENTS_CREATE", "CREATE", null);
        PaymentRequests.requireKey(key);
        if (paymentIds == null || paymentIds.isEmpty() || paymentIds.size() > MAXIMUM_PAYMENTS || paymentIds.stream().anyMatch(java.util.Objects::isNull)
                || Set.copyOf(paymentIds).size() != paymentIds.size()) throw new PaymentProblem(400, "INVALID_BATCH_PAYMENTS");
        String title = name(name), fingerprint = codec.hash(List.of("MANUAL", title, paymentIds.stream().map(UUID::toString).toList()));
        lock(actor, key);
        var repeated = find(actor, key, fingerprint);
        if (repeated.isPresent()) return view(repeated.get());
        var found = payments.findAllById(paymentIds);
        if (found.size() != paymentIds.size() || found.stream().anyMatch(payment -> !payment.getClientId().equals(actor.clientId()))) throw new PaymentProblem(404, "PAYMENT_NOT_FOUND");
        if (found.stream().anyMatch(payment -> payment.getState() != PaymentState.DRAFT && payment.getState() != PaymentState.READY)) throw new PaymentProblem(409, "INVALID_PAYMENT_STATE");
        if (items.existsByPaymentIdIn(paymentIds)) throw new PaymentProblem(409, "PAYMENT_ALREADY_IN_BATCH");
        return view(save(actor, key, fingerprint, title, BatchSource.MANUAL, paymentIds, null));
    }
    @Transactional(readOnly = true)
    public PaymentBatchPage list(PaymentActor actor, int page, int size) {
        read(actor); page(page, size);
        var found = batches.findByClientIdOrderByCreatedAtDescIdDesc(actor.clientId(), PageRequest.of(page, size));
        return new PaymentBatchPage(found.stream().map(this::view).toList(), page, size, found.hasNext());
    }
    @Transactional(readOnly = true)
    public PaymentBatch get(PaymentActor actor, UUID id) { read(actor); return view(found(actor, id)); }
    @Transactional(readOnly = true)
    public PaymentPage payments(PaymentActor actor, UUID id, int page, int size) {
        read(actor); page(page, size); found(actor, id);
        var part = items.findByBatchIdOrderByPosition(id, PageRequest.of(page, size));
        return new PaymentPage(ordered(part.getContent()).stream().map(codec::snapshot).toList(), page, size, part.hasNext());
    }

    /** Position, identity and current state of the next payments of a batch. */
    record Next(int position, UUID paymentId, PaymentState state, long revision) {}
    @Transactional(readOnly = true)
    List<Next> next(PaymentActor actor, UUID id, int after, int size) {
        found(actor, id);
        var part = items.findByBatchIdAndPositionGreaterThanOrderByPosition(id, after, PageRequest.of(0, size));
        var byId = ordered(part).stream().collect(Collectors.toMap(PaymentEntity::getId, payment -> payment));
        return part.stream().map(item -> { var payment = byId.get(item.getId()); return new Next(item.getPosition(), item.getId(), payment.getState(), payment.getRevision()); }).toList();
    }
    @Transactional(readOnly = true)
    Optional<PaymentBatchEntity> repeated(PaymentActor actor, String key, String fingerprint) { return find(actor, key, fingerprint); }
    @Transactional(readOnly = true)
    Map<String, List<BeneficiaryDetails>> recipients(PaymentActor actor, PaymentType type, Set<String> accounts) {
        if (accounts.isEmpty() || type == PaymentType.INTERNAL) return Map.of();
        return beneficiaries.findByAccounts(actor.clientId(), type, accounts).stream().map(entry -> codec.beneficiary(entry.getDetails()))
                .collect(Collectors.groupingBy(details -> details.beneficiary().account()));
    }
    /** "number|date" of the company's payments that were not cancelled or rejected. */
    @Transactional(readOnly = true)
    Set<String> usedNumbers(PaymentActor actor, Set<String> numbers) {
        return numbers.isEmpty() ? Set.of() : Set.copyOf(payments.usedNumbers(actor.clientId(), numbers));
    }
    PaymentImport createImported(PaymentActor actor, String key, String fingerprint, String name, List<PaymentData> valid, List<PaymentImport.Row> rows) {
        lock(actor, key);
        var repeated = find(actor, key, fingerprint);
        if (repeated.isPresent()) return codec.imported(repeated.get().getReport());
        var created = operations.createImported(actor, valid).iterator(); var ids = new ArrayList<UUID>(); var result = new ArrayList<PaymentImport.Row>();
        for (var row : rows) {
            if (row.status() != PaymentImport.Status.VALID) { result.add(row); continue; }
            var id = created.next(); ids.add(id);
            result.add(new PaymentImport.Row(row.line(), row.documentNumber(), PaymentImport.Status.IMPORTED, id, row.issues(), row.warnings()));
        }
        var batch = save(actor, key, fingerprint, name, BatchSource.IMPORT, ids, null);
        var report = PaymentImport.of(false, batch.getId(), result);
        batch.report(codec.json(report));
        return report;
    }

    /** Joins the caller's transaction, which also writes the payout lines and the report. */
    record PayoutBatch(PaymentBatchEntity batch, List<UUID> payments) {}
    PayoutBatch createPayout(PaymentActor actor, String key, String fingerprint, String name, List<PaymentData> instructions) {
        var ids = operations.createImported(actor, instructions);
        return new PayoutBatch(save(actor, key, fingerprint, name, BatchSource.PAYOUT, ids, null), ids);
    }
    /** Serializes requests with this key and returns the batch an earlier one created. */
    Optional<PaymentBatchEntity> claim(PaymentActor actor, String key, String fingerprint) { lock(actor, key); return find(actor, key, fingerprint); }

    private PaymentBatchEntity save(PaymentActor actor, String key, String fingerprint, String name, BatchSource source, List<UUID> paymentIds, String report) {
        var batch = batches.saveAndFlush(new PaymentBatchEntity(actor.clientId(), actor.userId(), name, source, key, fingerprint, report, clock.instant()));
        var entries = new ArrayList<BatchItemEntity>();
        for (UUID payment : paymentIds) entries.add(new BatchItemEntity(payment, batch.getId(), actor.clientId(), entries.size() + 1));
        items.saveAllAndFlush(entries);
        auditEvents.success("PAYMENT_BATCH_CREATED", "CREATE", "PAYMENT_BATCH", batch.getId(), 1L, actor.clientId());
        return batch;
    }
    private void lock(PaymentActor actor, String key) { locks.lock("batch:" + actor.clientId() + ":" + actor.userId() + ":" + key); }
    private Optional<PaymentBatchEntity> find(PaymentActor actor, String key, String fingerprint) {
        var existing = batches.findByClientIdAndCreatedByAndRequestKey(actor.clientId(), actor.userId(), key);
        if (existing.isPresent() && !existing.get().getFingerprint().equals(fingerprint)) throw new PaymentProblem(409, "IDEMPOTENCY_CONFLICT");
        return existing;
    }
    private List<PaymentEntity> ordered(List<BatchItemEntity> part) {
        var byId = payments.findAllById(part.stream().map(BatchItemEntity::getId).toList()).stream().collect(Collectors.toMap(PaymentEntity::getId, payment -> payment));
        return part.stream().map(item -> byId.get(item.getId())).toList();
    }
    private PaymentBatch view(PaymentBatchEntity batch) {
        var totals = batches.totals(batch.getId()).stream().map(total -> new BatchTotal(PaymentState.valueOf(total.getState()), total.getCurrency(), total.getCount(), total.getAmount())).toList();
        return new PaymentBatch(batch.getId(), batch.getName(), batch.getSource(), batch.getCreatedBy(), batch.getCreatedAt(), totals);
    }
    private PaymentBatchEntity found(PaymentActor actor, UUID id) { return batches.findByIdAndClientId(id, actor.clientId()).orElseThrow(() -> new PaymentProblem(404, "PAYMENT_BATCH_NOT_FOUND")); }
    private void read(PaymentActor actor) { PaymentAccessPolicy.require(access, actor, "PAYMENTS_READ", "READ", null); }
    private static void page(int page, int size) { if (page < 0 || page > 10_000 || size < 1 || size > 100) throw new PaymentProblem(400, "INVALID_PAGE"); }
    static String name(String value) {
        if (value == null || value.isBlank() || value.strip().length() > 140 || value.codePoints().anyMatch(Character::isISOControl)) throw new PaymentProblem(400, "INVALID_BATCH_NAME");
        return value.strip();
    }
}
