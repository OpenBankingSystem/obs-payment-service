package ua.obs.payment.web;

import jakarta.validation.Valid;
import java.net.URI;
import java.util.List;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import ua.obs.payment.application.StandingOrders;
import ua.obs.payment.audit.AuditAttempt;
import ua.obs.payment.domain.*;
import ua.obs.payment.integration.security.CurrentUser;

@RestController
@RequestMapping("/api/v1/payments/standing-orders")
public class StandingOrderController {
    private final StandingOrders orders;
    public StandingOrderController(StandingOrders orders) { this.orders = orders; }

    @PostMapping
    @AuditAttempt(action="STANDING_ORDER_CREATED",operation="CREATE",resourceType="STANDING_ORDER")
    public ResponseEntity<StandingOrder> create(@CurrentUser PaymentActor actor, @RequestHeader("Idempotency-Key") String key, @RequestBody StandingOrderRequest request) {
        var created = orders.create(actor, key, request.name(), request.data());
        return ResponseEntity.created(URI.create("/api/v1/payments/standing-orders/" + created.id())).body(created);
    }
    @GetMapping
    public StandingOrderPage list(@CurrentUser PaymentActor actor, @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "50") int size) { return orders.list(actor, page, size); }

    @GetMapping("/{id}")
    public StandingOrder get(@CurrentUser PaymentActor actor, @PathVariable UUID id) { return orders.get(actor, id); }

    @GetMapping("/{id}/payments")
    public List<StandingOrderRun> payments(@CurrentUser PaymentActor actor, @PathVariable UUID id, @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "50") int size) {
        return orders.payments(actor, id, page, size);
    }
    @PutMapping("/{id}")
    @AuditAttempt(action="STANDING_ORDER_REPLACED",operation="UPDATE",resourceType="STANDING_ORDER",resourceIndex=1)
    public StandingOrder replace(@CurrentUser PaymentActor actor, @PathVariable UUID id, @RequestBody StandingOrderRequest request) {
        return orders.replace(actor, id, request.expectedRevision() == null ? 0 : request.expectedRevision(), request.name(), request.data());
    }
    @PostMapping("/{id}/ready")
    @AuditAttempt(action="STANDING_ORDER_READY",operation="UPDATE",resourceType="STANDING_ORDER",resourceIndex=1)
    public StandingOrder ready(@CurrentUser PaymentActor actor, @PathVariable UUID id, @Valid @RequestBody PaymentRevisionRequest request) { return orders.ready(actor, id, request.expectedRevision()); }

    @PostMapping("/{id}/activate")
    @AuditAttempt(action="STANDING_ORDER_ACTIVATED",operation="SUBMIT",resourceType="STANDING_ORDER",resourceIndex=1)
    public StandingOrder activate(@CurrentUser PaymentActor actor, @PathVariable UUID id, @Valid @RequestBody PaymentRevisionRequest request) { return orders.activate(actor, id, request.expectedRevision()); }

    @PostMapping("/{id}/pause")
    @AuditAttempt(action="STANDING_ORDER_PAUSED",operation="CANCEL",resourceType="STANDING_ORDER",resourceIndex=1)
    public StandingOrder pause(@CurrentUser PaymentActor actor, @PathVariable UUID id, @Valid @RequestBody PaymentRevisionRequest request) { return orders.pause(actor, id, request.expectedRevision()); }

    @PostMapping("/{id}/cancel")
    @AuditAttempt(action="STANDING_ORDER_CANCELLED",operation="CANCEL",resourceType="STANDING_ORDER",resourceIndex=1)
    public StandingOrder cancel(@CurrentUser PaymentActor actor, @PathVariable UUID id, @Valid @RequestBody PaymentRevisionRequest request) { return orders.cancel(actor, id, request.expectedRevision()); }
}
