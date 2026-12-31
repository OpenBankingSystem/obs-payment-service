package ua.obs.payment.application;

import java.time.Clock;
import java.util.*;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ua.obs.payment.domain.*;
import ua.obs.payment.integration.PaymentAccess;
import ua.obs.payment.persistence.*;

/** Life of a recurring payment order: prepared like a payment, signed once, then started and stopped by the company. */
@Service
@Transactional
public class StandingOrders {
    private final StandingOrderRepository orders;
    private final StandingOrderRunRepository runs;
    private final PaymentRepository payments;
    private final PaymentAccess access;
    private final PaymentValidation validation;
    private final PaymentTestSigningPolicy testSigning;
    private final WorkingDays days;
    private final PaymentCodec codec;
    private final RequestLocks locks;
    private final Clock clock;
    private final ua.obs.payment.audit.ServiceAudit auditEvents;
    public StandingOrders(StandingOrderRepository orders, StandingOrderRunRepository runs, PaymentRepository payments, PaymentAccess access, PaymentValidation validation,
            PaymentTestSigningPolicy testSigning, WorkingDays days, PaymentCodec codec, RequestLocks locks, Clock clock, ua.obs.payment.audit.ServiceAudit auditEvents) {
        this.orders = orders; this.runs = runs; this.payments = payments; this.access = access; this.validation = validation; this.testSigning = testSigning;
        this.days = days; this.codec = codec; this.locks = locks; this.clock = clock; this.auditEvents = auditEvents;
    }
    @ua.obs.payment.audit.AuditAttempt(action="STANDING_ORDER_CREATED", operation="CREATE", resourceType="STANDING_ORDER")
    public StandingOrder create(PaymentActor actor, String key, String name, StandingOrderData submitted) {
        require(actor, "PAYMENTS_CREATE", "CREATE"); PaymentRequests.requireKey(key);
        var data = alphabetic(submitted);
        String title = PaymentBatches.name(name); structural(data); String hash = codec.hash(data);
        locks.lock("standing-order:" + actor.clientId() + ":" + actor.userId() + ":" + key);
        var existing = orders.findByClientIdAndCreatedByAndRequestKey(actor.clientId(), actor.userId(), key);
        if (existing.isPresent()) {
            if (existing.get().getState() == StandingOrderState.DRAFT && existing.get().getContentHash().equals(hash) && existing.get().getName().equals(title)) return view(existing.get());
            throw new PaymentProblem(409, "IDEMPOTENCY_CONFLICT");
        }
        return changed(orders.saveAndFlush(new StandingOrderEntity(actor.clientId(), actor.userId(), key, title, codec.json(data), hash, clock.instant())), "STANDING_ORDER_CREATED", "CREATE", actor.auditCaller());
    }
    @ua.obs.payment.audit.AuditAttempt(action="STANDING_ORDER_REPLACED", operation="UPDATE", resourceType="STANDING_ORDER", resourceIndex=1)
    public StandingOrder replace(PaymentActor actor, UUID id, long revision, String name, StandingOrderData submitted) {
        var data = alphabetic(submitted);
        require(actor, "PAYMENTS_CREATE", "CREATE"); structural(data);
        var order = locked(actor.clientId(), id, revision, StandingOrderState.DRAFT);
        order.replace(PaymentBatches.name(name), codec.json(data), codec.hash(data), clock.instant());
        return changed(order, "STANDING_ORDER_REPLACED", "UPDATE", actor.auditCaller());
    }
    private static StandingOrderData alphabetic(StandingOrderData data) {
        return data == null || data.payment() == null ? data : new StandingOrderData(data.payment().withAlphabeticCurrency(), data.schedule());
    }
    /** Fixes the content for signing. */
    @ua.obs.payment.audit.AuditAttempt(action="STANDING_ORDER_READY", operation="UPDATE", resourceType="STANDING_ORDER", resourceIndex=1)
    public StandingOrder ready(PaymentActor actor, UUID id, long revision) {
        require(actor, "PAYMENTS_CREATE", "CREATE");
        var order = locked(actor.clientId(), id, revision, StandingOrderState.DRAFT);
        // As for a payment: a draft with a numeric code from before the conversion.
        var stored = codec.standingOrder(order.getInstruction()); var data = alphabetic(stored);
        if (!data.equals(stored)) order.replace(order.getName(), codec.json(data), codec.hash(data), clock.instant());
        usable(actor, order);
        if (codec.standingOrder(order.getInstruction()).schedule().startDate().isBefore(days.today()))
            throw new PaymentValidationProblem(List.of(new ValidationIssue("schedule.startDate", "IN_THE_PAST")));
        order.transition(StandingOrderState.READY, clock.instant());
        return changed(order, "STANDING_ORDER_READY", "UPDATE", actor.auditCaller());
    }
    /** Called only by the signing workload, like the authorization of a payment. */
    @ua.obs.payment.audit.AuditAttempt(action="STANDING_ORDER_AUTHORIZED", operation="SIGN", resourceType="STANDING_ORDER", clientIndex=0, resourceIndex=1, callerIndex=5)
    public StandingOrder authorize(UUID clientId, UUID id, long revision, String contentHash, String reference, String workload) {
        if (reference == null || reference.isBlank() || reference.length() > 255 || reference.chars().anyMatch(Character::isISOControl)) throw new PaymentProblem(400, "INVALID_AUTHORIZATION_REFERENCE");
        testSigning.checkReference(reference);
        var order = orders.lock(id, clientId).orElseThrow(StandingOrders::missing);
        // A repeated call after a lost response.
        if (order.getState() == StandingOrderState.AUTHORIZED && reference.equals(order.getAuthorizationReference()) && order.getRevision() == revision + 1) return view(order);
        if (order.getRevision() != revision) throw new PaymentProblem(409, "REVISION_CONFLICT");
        if (order.getState() != StandingOrderState.READY) throw new PaymentProblem(409, "INVALID_PAYMENT_STATE");
        if (!order.getContentHash().equals(contentHash)) throw new PaymentProblem(409, "CONTENT_HASH_MISMATCH");
        order.authorize(reference, clock.instant());
        return changed(order, "STANDING_ORDER_AUTHORIZED", "SIGN", workload);
    }
    /** Starts a signed order or continues a paused one. Payments whose day has passed meanwhile are skipped, never paid at once. */
    @ua.obs.payment.audit.AuditAttempt(action="STANDING_ORDER_ACTIVATED", operation="SUBMIT", resourceType="STANDING_ORDER", resourceIndex=1)
    public StandingOrder activate(PaymentActor actor, UUID id, long revision) {
        require(actor, "PAYMENTS_SEND", "SEND");
        var order = locked(actor.clientId(), id, revision, StandingOrderState.AUTHORIZED, StandingOrderState.PAUSED);
        testSigning.checkReference(order.getAuthorizationReference()); usable(actor, order);
        var data = codec.standingOrder(order.getInstruction());
        if (!order.getContentHash().equals(codec.hash(data))) throw new PaymentProblem(409, "CONTENT_HASH_MISMATCH");
        int number = data.schedule().firstFrom(days.today()), created = runs.findByOrderIdOrderByNumberDesc(id, PageRequest.of(0, 1)).stream().mapToInt(StandingOrderRunEntity::getNumber).findFirst().orElse(0);
        number = Math.max(number, created + 1);
        if (number > data.schedule().count()) throw new PaymentProblem(409, "STANDING_ORDER_FINISHED");
        order.activate(actor.userId(), number, days.shift(data.schedule().date(number), data.schedule().nonWorkingDay()), clock.instant());
        return changed(order, "STANDING_ORDER_ACTIVATED", "SUBMIT", actor.auditCaller());
    }
    @ua.obs.payment.audit.AuditAttempt(action="STANDING_ORDER_PAUSED", operation="CANCEL", resourceType="STANDING_ORDER", resourceIndex=1)
    public StandingOrder pause(PaymentActor actor, UUID id, long revision) {
        require(actor, "PAYMENTS_CANCEL", "CANCEL");
        var order = locked(actor.clientId(), id, revision, StandingOrderState.ACTIVE); order.transition(StandingOrderState.PAUSED, clock.instant());
        return changed(order, "STANDING_ORDER_PAUSED", "CANCEL", actor.auditCaller());
    }
    @ua.obs.payment.audit.AuditAttempt(action="STANDING_ORDER_CANCELLED", operation="CANCEL", resourceType="STANDING_ORDER", resourceIndex=1)
    public StandingOrder cancel(PaymentActor actor, UUID id, long revision) {
        require(actor, "PAYMENTS_CANCEL", "CANCEL");
        var order = locked(actor.clientId(), id, revision, StandingOrderState.DRAFT, StandingOrderState.READY, StandingOrderState.AUTHORIZED, StandingOrderState.ACTIVE, StandingOrderState.PAUSED);
        order.transition(StandingOrderState.CANCELLED, clock.instant());
        return changed(order, "STANDING_ORDER_CANCELLED", "CANCEL", actor.auditCaller());
    }
    @Transactional(readOnly = true)
    public StandingOrder get(PaymentActor actor, UUID id) { require(actor, "PAYMENTS_READ", "READ"); return view(found(actor, id)); }
    @Transactional(readOnly = true)
    public StandingOrderPage list(PaymentActor actor, int page, int size) {
        require(actor, "PAYMENTS_READ", "READ"); page(page, size);
        var result = orders.findByClientIdOrderByCreatedAtDescIdDesc(actor.clientId(), PageRequest.of(page, size));
        return new StandingOrderPage(result.stream().map(this::view).toList(), page, size, result.hasNext());
    }
    @Transactional(readOnly = true)
    public List<StandingOrderRun> payments(PaymentActor actor, UUID id, int page, int size) {
        require(actor, "PAYMENTS_READ", "READ"); page(page, size); found(actor, id);
        var part = runs.findByOrderIdOrderByNumberDesc(id, PageRequest.of(page, size)).getContent(); var byId = new HashMap<UUID, PaymentEntity>();
        payments.findAllById(part.stream().map(StandingOrderRunEntity::getId).toList()).forEach(payment -> byId.put(payment.getId(), payment));
        return part.stream().map(run -> { var payment = byId.get(run.getId());
            return new StandingOrderRun(run.getNumber(), run.getNominalDate(), run.getId(), payment.getState(), payment.getFailureCode(), run.isPending() ? run.getLastCode() : null); }).toList();
    }
    /** Null for an ordinary payment. */
    @Transactional(readOnly = true)
    public StandingOrderMandate mandate(UUID paymentId) {
        return runs.findById(paymentId).map(run -> { var order = orders.findById(run.getOrderId()).orElseThrow();
            return new StandingOrderMandate(order.getId(), order.getRevision(), order.getContentHash(), run.getNumber(), run.getNominalDate(), codec.standingOrder(order.getInstruction())); }).orElse(null);
    }

    private void usable(PaymentActor actor, StandingOrderEntity order) {
        var data = codec.standingOrder(order.getInstruction()); var issues = data.validate();
        if (!issues.isEmpty()) throw new PaymentValidationProblem(issues);
        // Limits and account rights are those of the person who prepares or starts the order.
        validation.requireValid(actor, data.payment(1, data.schedule().startDate()));
    }
    private static void structural(StandingOrderData data) {
        if (data == null || data.payment() == null) throw new PaymentProblem(400, "INVALID_REQUEST");
        var issues = PaymentRules.validate(data.payment(), false);
        if (!issues.isEmpty()) throw new PaymentValidationProblem(issues);
    }
    private StandingOrderEntity locked(UUID clientId, UUID id, long revision, StandingOrderState... states) {
        var order = orders.lock(id, clientId).orElseThrow(StandingOrders::missing);
        if (order.getRevision() != revision) throw new PaymentProblem(409, "REVISION_CONFLICT");
        if (!List.of(states).contains(order.getState())) throw new PaymentProblem(409, "INVALID_STANDING_ORDER_STATE");
        return order;
    }
    private StandingOrder changed(StandingOrderEntity order, String action, String operation, String caller) {
        orders.flush();
        auditEvents.outcome(auditEvents.caller(caller, order.getClientId()), action, operation, "STANDING_ORDER", order.getId(), order.getRevision(), "SUCCESS", null);
        return view(order);
    }
    private StandingOrder view(StandingOrderEntity order) { return order.snapshot(codec.standingOrder(order.getInstruction())); }
    private StandingOrderEntity found(PaymentActor actor, UUID id) { return orders.findByIdAndClientId(id, actor.clientId()).orElseThrow(StandingOrders::missing); }
    private void require(PaymentActor actor, String feature, String action) { PaymentAccessPolicy.require(access, actor, feature, action, null); }
    private static void page(int page, int size) { if (page < 0 || page > 10_000 || size < 1 || size > 100) throw new PaymentProblem(400, "INVALID_PAGE"); }
    // The signing service already treats this code as final.
    private static PaymentProblem missing() { return new PaymentProblem(404, "PAYMENT_NOT_FOUND"); }
}
