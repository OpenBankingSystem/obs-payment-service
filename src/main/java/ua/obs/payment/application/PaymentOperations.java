package ua.obs.payment.application;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ua.obs.payment.domain.*;
import ua.obs.payment.integration.*;
import ua.obs.payment.persistence.*;
import java.time.*;
import java.util.*;

@Service
@Transactional
public class PaymentOperations {
    private final ua.obs.payment.audit.ServiceAudit auditEvents;
    private final PaymentRepository payments;
    private final PaymentHistoryRepository history;
    private final PaymentRequests requests;
    private final BankEventRepository bankEvents;
    private final DispatchOutboxRepository outbox;
    private final PaymentAccess access;
    private final PaymentCodec codec;
    private final RequestLocks locks;
    private final Clock clock;
    private final PaymentTestSigningPolicy testSigning;
    private final PaymentValidation validation;
    private final ua.obs.payment.integration.compliance.PaymentScreening screening;
    private final ua.obs.payment.integration.antifraud.PaymentRisk risk;
    private final PaymentRiskReviews reviews;
    private final BeneficiaryDirectory beneficiaries;
    public PaymentOperations(PaymentRepository payments, PaymentHistoryRepository history, PaymentRequests requests,
            BankEventRepository bankEvents, DispatchOutboxRepository outbox, PaymentAccess access, PaymentCodec codec, RequestLocks locks, Clock clock,
            PaymentTestSigningPolicy testSigning, PaymentValidation validation, ua.obs.payment.integration.compliance.PaymentScreening screening,
            ua.obs.payment.integration.antifraud.PaymentRisk risk, PaymentRiskReviews reviews, BeneficiaryDirectory beneficiaries, ua.obs.payment.audit.ServiceAudit auditEvents) {
        this.payments = payments; this.history = history; this.requests = requests; this.bankEvents = bankEvents;
        this.outbox = outbox; this.access = access; this.codec = codec; this.locks = locks; this.clock = clock;
        this.testSigning = testSigning;
        this.validation = validation;
        this.screening = screening;
        this.risk = risk; this.reviews = reviews; this.beneficiaries = beneficiaries;
        this.auditEvents = auditEvents;
    }
    @ua.obs.payment.audit.AuditAttempt(action="PAYMENT_CREATED", operation="CREATE", resourceType="PAYMENT")
    public PaymentSnapshot create(PaymentActor actor, String key, PaymentData submitted) {
        permission(actor, "PAYMENTS_CREATE", "CREATE", null);
        return requests.execute(actor, key, new Command("CREATE", null, null, submitted, null, null), () -> {
            var data = submitted == null ? null : submitted.withAlphabeticCurrency();
            validation.requireStructural(data);
            var now = clock.instant();
            var payment = payments.saveAndFlush(new PaymentEntity(actor.clientId(), actor.userId(), codec.json(data), codec.hash(data), now));
            audit(payment, null, "CREATE", actor.auditCaller(), null, now);
            return codec.snapshot(payment);
        });
    }
    /** Creates a complete UAH draft; signing and submission remain separate lifecycle steps. */
    @ua.obs.payment.audit.AuditAttempt(action="PAYMENT_CREATED", operation="CREATE", resourceType="PAYMENT")
    public PaymentSnapshot createUah(PaymentActor actor, String key, PaymentData data) {
        permission(actor, "PAYMENTS_CREATE", "CREATE", null);
        return requests.execute(actor, key, new Command("CREATE_UAH", null, null, data, null, null), () -> {
            var prepared = UahPaymentPreparation.prepare(access, actor, data == null ? null : data.withAlphabeticCurrency());
            validation.requireValid(actor, prepared);
            var now = clock.instant();
            var payment = payments.saveAndFlush(new PaymentEntity(actor.clientId(), actor.userId(), codec.json(prepared), codec.hash(prepared), now));
            audit(payment, null, "CREATE_UAH", actor.auditCaller(), null, now);
            return codec.snapshot(payment);
        });
    }
    /** Drafts of one checked import file, inside the transaction that also stores its batch. */
    List<UUID> createImported(PaymentActor actor, List<PaymentData> instructions) {
        var created = new ArrayList<UUID>(); var now = clock.instant();
        for (var data : instructions) {
            validation.requireStructural(data);
            var payment = payments.saveAndFlush(new PaymentEntity(actor.clientId(), actor.userId(), codec.json(data), codec.hash(data), now));
            audit(payment, null, "CREATE", actor.auditCaller(), null, now);
            created.add(payment.getId());
        }
        return created;
    }
    @ua.obs.payment.audit.AuditAttempt(action="PAYMENT_REPLACED", operation="UPDATE", resourceType="PAYMENT", resourceIndex=2)
    public PaymentSnapshot replace(PaymentActor actor, String key, UUID id, long revision, PaymentData submitted) {
        permission(actor, "PAYMENTS_CREATE", "CREATE", id);
        return requests.execute(actor, key, new Command("REPLACE", id, revision, submitted, null, null), () -> {
            var data = submitted == null ? null : submitted.withAlphabeticCurrency();
            var payment = locked(actor.clientId(), id, revision); state(payment, PaymentState.DRAFT); validation.requireStructural(data);
            payment.replace(codec.json(data), codec.hash(data), clock.instant());
            return changed(payment, PaymentState.DRAFT, "REPLACE", actor.auditCaller(), null);
        });
    }
    @ua.obs.payment.audit.AuditAttempt(action="PAYMENT_READY", operation="UPDATE", resourceType="PAYMENT", resourceIndex=2)
    public PaymentSnapshot ready(PaymentActor actor, String key, UUID id, long revision) {
        permission(actor, "PAYMENTS_CREATE", "CREATE", id);
        return requests.execute(actor, key, new Command("READY", id, revision, null, null, null), () -> {
            var payment = locked(actor.clientId(), id, revision); state(payment, PaymentState.DRAFT);
            // A draft saved with a numeric code before those were converted; nothing has been signed yet.
            var stored = codec.data(payment.getInstruction()); var data = stored.withAlphabeticCurrency();
            validation.requireValid(actor, data);
            if (data != stored) payment.replace(codec.json(data), codec.hash(data), clock.instant());
            payment.transition(PaymentState.READY, clock.instant());
            return changed(payment, PaymentState.DRAFT, "READY", actor.auditCaller(), null);
        });
    }
    @ua.obs.payment.audit.AuditAttempt(action="PAYMENT_CANCELLED", operation="CANCEL", resourceType="PAYMENT", resourceIndex=2)
    public PaymentSnapshot cancel(PaymentActor actor, String key, UUID id, long revision) {
        permission(actor, "PAYMENTS_CANCEL", "CANCEL", id);
        return requests.execute(actor, key, new Command("CANCEL", id, revision, null, null, null), () -> {
            var payment = locked(actor.clientId(), id, revision); var from = payment.getState();
            if (!Set.of(PaymentState.DRAFT, PaymentState.READY, PaymentState.AUTHORIZED, PaymentState.UNDER_REVIEW).contains(from)) throw new PaymentProblem(409, "INVALID_PAYMENT_STATE");
            payment.transition(PaymentState.CANCELLED, clock.instant());
            return changed(payment, from, "CANCEL", actor.auditCaller(), null);
        });
    }
    @ua.obs.payment.audit.AuditAttempt(action="PAYMENT_SUBMITTED", operation="SUBMIT", resourceType="PAYMENT", resourceIndex=2)
    public PaymentSnapshot submit(PaymentActor actor, String key, UUID id, long revision) {
        permission(actor, "PAYMENTS_SEND", "SEND", id);
        return requests.execute(actor, key, new Command("SUBMIT", id, revision, null, null, null), () -> {
            var payment = locked(actor.clientId(), id, revision); state(payment, PaymentState.AUTHORIZED);
            testSigning.checkReference(payment.getAuthorizationReference());
            var data = codec.data(payment.getInstruction()); validation.requireValid(actor, data);
            if (!payment.getContentHash().equals(codec.hash(data))) throw new PaymentProblem(409, "CONTENT_HASH_MISMATCH");
            screening.requireClear(actor.clientId(), id, data);
            var assessment = risk.assess(new ua.obs.payment.integration.antifraud.PaymentRisk.Submission(actor.clientId(), actor.userId(),
                    id, revision, payment.getContentHash(), clock.instant(), data));
            var code = reviews.apply(payment, data, assessment);
            return changed(payment, PaymentState.AUTHORIZED, "SUBMIT", actor.auditCaller(), code);
        });
    }
    /** Explicit operator retry reuses the original bank deduplication identity and signed content. */
    @ua.obs.payment.audit.AuditAttempt(action="PAYMENT_RETRIED", operation="SUBMIT", resourceType="PAYMENT", resourceIndex=2)
    public PaymentSnapshot retry(PaymentActor actor, String key, UUID id, long revision) {
        permission(actor, "PAYMENTS_SEND", "SEND", id);
        return requests.execute(actor, key, new Command("RETRY", id, revision, null, null, null), () -> {
            if (id == null) throw new PaymentProblem(400, "INVALID_PAYMENT_ID");
            if (!payments.existsByIdAndClientId(id, actor.clientId())) throw new PaymentProblem(404, "PAYMENT_NOT_FOUND");
            // Dispatch always locks outbox before payment; retaining that order prevents a retry/claim deadlock.
            var dispatch = outbox.lockByPaymentId(id).orElseThrow(() -> new PaymentProblem(409, "PAYMENT_NOT_RETRYABLE"));
            var payment = locked(actor.clientId(), id, revision);
            testSigning.checkReference(payment.getAuthorizationReference());
            var from = payment.getState();
            // With an unknown outcome this only repeats the lookup now; the bank must first deny the earlier attempt.
            boolean allowed = payment.sendingExhausted() && "DONE".equals(dispatch.getState()) && dispatch.isRetryAllowed()
                    || from == PaymentState.OUTCOME_UNKNOWN && "PENDING".equals(dispatch.getState());
            if (!allowed) throw new PaymentProblem(409, "PAYMENT_NOT_RETRYABLE");
            var data = codec.data(payment.getInstruction()); validation.requireValid(actor, data);
            if (!payment.getContentHash().equals(codec.hash(data))) throw new PaymentProblem(409, "CONTENT_HASH_MISMATCH");
            screening.requireClear(actor.clientId(), id, data);
            var now = clock.instant(); var scheduled = data.documentDate().atStartOfDay(ZoneId.of("Europe/Kyiv")).toInstant();
            dispatch.requeue(scheduled.isAfter(now) ? scheduled : now, now);
            payment.transition(PaymentState.QUEUED, now);
            return changed(payment, from, "RETRY", actor.auditCaller(), null);
        });
    }
    /** Called only by the authenticated signing workload, after its own signature verification. */
    @ua.obs.payment.audit.AuditAttempt(action="PAYMENT_AUTHORIZED", operation="SIGN", resourceType="PAYMENT", clientIndex=0, resourceIndex=1, callerIndex=6)
    public PaymentSnapshot authorize(UUID clientId, UUID id, long revision, String contentHash, String reference, String key, String workload) {
        trusted(clientId, workload); bounded(reference, 255, "INVALID_AUTHORIZATION_REFERENCE");
        testSigning.checkReference(reference);
        if (contentHash == null || !contentHash.matches("[0-9a-f]{64}")) throw new PaymentProblem(400, "INVALID_CONTENT_HASH");
        return requests.execute(clientId, "workload:" + workload, key, new Command("AUTHORIZE", id, revision, null, contentHash, reference), () -> {
            var payment = locked(clientId, id, revision); state(payment, PaymentState.READY);
            if (!payment.getContentHash().equals(contentHash)) throw new PaymentProblem(409, "CONTENT_HASH_MISMATCH");
            payment.authorize(reference, clock.instant());
            return changed(payment, PaymentState.READY, "AUTHORIZE", workload, null);
        });
    }
    /** Bank event IDs are scoped to the client, persisted indefinitely, and cannot be reused for different content. */
    @ua.obs.payment.audit.AuditAttempt(action="PAYMENT_BANK_STATUS_CHANGED", operation="UPDATE", resourceType="PAYMENT", clientIndex=0, resourceIndex=1, callerIndex=5)
    public PaymentSnapshot bankStatus(UUID clientId, UUID id, String bankPaymentId, PaymentState next, String eventId, String workload,
            String contentHash) {
        trusted(clientId, workload); bounded(bankPaymentId, 255, "INVALID_BANK_PAYMENT_ID"); PaymentRequests.requireKey(eventId);
        if (next != PaymentState.EXECUTED && next != PaymentState.REJECTED) throw new PaymentProblem(400, "INVALID_BANK_STATE");
        var fingerprint = codec.hash(new BankEvent(id, bankPaymentId, next));
        locks.lock("bank-event:" + clientId + ":" + eventId);
        var existing = bankEvents.findByClientIdAndEventKey(clientId, eventId);
        if (existing.isPresent()) {
            if (!existing.get().getFingerprint().equals(fingerprint)) throw new PaymentProblem(409, "IDEMPOTENCY_CONFLICT");
            return codec.snapshot(existing.get().getResponse());
        }
        // The dispatcher locks in the same order.
        var dispatch = outbox.lockByPaymentId(id);
        var payment = payments.lock(id, clientId).orElseThrow(() -> new PaymentProblem(404, "PAYMENT_NOT_FOUND"));
        if (payment.getBankPaymentId() == null && dispatch.isPresent()) adopt(payment, dispatch.get(), bankPaymentId, contentHash, workload);
        if (!bankPaymentId.equals(payment.getBankPaymentId())) throw new PaymentProblem(409, "BANK_PAYMENT_ID_MISMATCH");
        PaymentSnapshot response;
        if (payment.getState() == next) response = codec.snapshot(payment);
        else {
            state(payment, PaymentState.IN_BANK);
            if (next == PaymentState.REJECTED) payment.reject(clock.instant()); else payment.transition(next, clock.instant());
            response = changed(payment, PaymentState.IN_BANK, "BANK_STATUS", workload, next == PaymentState.REJECTED ? "BANK_REJECTED" : null);
            if (next == PaymentState.EXECUTED) beneficiaries.remember(payment, codec.data(payment.getInstruction()));
        }
        bankEvents.save(new BankEventEntity(clientId, eventId, fingerprint, codec.json(response), clock.instant()));
        return response;
    }
    /** The answer to our submission was lost and the bank's own report is the first news of it. */
    private void adopt(PaymentEntity payment, DispatchOutboxEntity dispatch, String bankPaymentId, String contentHash, String workload) {
        var from = payment.getState();
        boolean sent = dispatch.isReconciliationRequired() && (payment.sendingExhausted()
                || Set.of(PaymentState.QUEUED, PaymentState.SENDING, PaymentState.OUTCOME_UNKNOWN).contains(from));
        // Without the hash the connector repeats the event until the acceptance is stored.
        if (!sent || contentHash == null) return;
        if (!contentHash.equals(payment.getContentHash())) throw new PaymentProblem(409, "CONTENT_HASH_MISMATCH");
        if (!bankPaymentId.equals(bankPaymentId.strip())) throw new PaymentProblem(400, "INVALID_BANK_PAYMENT_ID");
        var now = clock.instant();
        payment.sent(bankPaymentId, now); dispatch.done(null, now);
        changed(payment, from, "BANK_ACCEPTANCE", workload, null);
    }
    private void permission(PaymentActor actor, String feature, String action, UUID resource) {
        PaymentAccessPolicy.require(access, actor, feature, action, resource);
    }
    private PaymentEntity locked(UUID clientId, UUID id, long revision) {
        if (id == null) throw new PaymentProblem(400, "INVALID_PAYMENT_ID");
        if (revision < 1) throw new PaymentProblem(400, "INVALID_REVISION");
        var payment = payments.lock(id, clientId).orElseThrow(() -> new PaymentProblem(404, "PAYMENT_NOT_FOUND"));
        if (payment.getRevision() != revision) throw new PaymentProblem(409, "REVISION_CONFLICT"); return payment;
    }
    private static void state(PaymentEntity payment, PaymentState expected) { if (payment.getState() != expected) throw new PaymentProblem(409, "INVALID_PAYMENT_STATE"); }
    private PaymentSnapshot changed(PaymentEntity payment, PaymentState from, String operation, String caller, String code) {
        payments.flush(); audit(payment, from, operation, caller, code, clock.instant()); return codec.snapshot(payment);
    }
    private void audit(PaymentEntity payment, PaymentState from, String operation, String caller, String code, Instant now) {
        history.save(new PaymentHistoryEntity(payment, from, operation, caller, code, now));
        {
            String action = switch(operation) { case "CREATE", "CREATE_UAH" -> "PAYMENT_CREATED"; case "REPLACE" -> "PAYMENT_REPLACED"; case "AUTHORIZE" -> "PAYMENT_AUTHORIZED"; case "SUBMIT" -> "PAYMENT_SUBMITTED"; case "RETRY" -> "PAYMENT_RETRIED"; case "CANCEL" -> "PAYMENT_CANCELLED"; case "BANK_ACCEPTANCE" -> "PAYMENT_DISPATCH_ACCEPTED"; case "BANK_STATUS" -> payment.getState()==PaymentState.REJECTED ? "PAYMENT_BANK_REJECTED" : "PAYMENT_EXECUTED"; default -> "PAYMENT_READY"; };
            String kind = switch(operation) { case "CREATE", "CREATE_UAH" -> "CREATE"; case "AUTHORIZE" -> "SIGN"; case "SUBMIT", "RETRY" -> "SUBMIT"; case "CANCEL" -> "CANCEL"; default -> "UPDATE"; };
            var context=auditEvents.caller(caller,payment.getClientId());
            auditEvents.outcome(context,action,kind,"PAYMENT",payment.getId(),payment.getRevision(), code==null?"SUCCESS":"FAILED",code);
        }
    }
    private static void bounded(String value, int length, String code) { if (value == null || value.isBlank() || value.length() > length || value.codePoints().anyMatch(Character::isISOControl)) throw new PaymentProblem(400, code); }
    private static void trusted(UUID clientId, String workload) { if (clientId == null) throw new PaymentProblem(400, "INVALID_CLIENT_ID"); bounded(workload, 200, "INVALID_WORKLOAD"); }
    private record Command(String operation, UUID id, Long expectedRevision, PaymentData data, String contentHash, String authorizationReference) { }
    private record BankEvent(UUID id, String bankPaymentId, PaymentState state) { }
}
