package ua.obs.payment.web;

import jakarta.validation.Valid;
import java.net.URI;
import java.util.List;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import ua.obs.payment.application.PaymentOperations;
import ua.obs.payment.application.PaymentReads;
import ua.obs.payment.domain.*;
import ua.obs.payment.integration.security.CurrentUser;

@RestController
@RequestMapping("/api/v1/payments")
public class PaymentController {
    private final PaymentOperations operations;
    private final PaymentReads reads;
    public PaymentController(PaymentOperations operations, PaymentReads reads) {
        this.operations = operations;
        this.reads = reads;
    }

    @PostMapping
    @ua.obs.payment.audit.AuditAttempt(action="PAYMENT_CREATED",operation="CREATE",resourceType="PAYMENT")
    public ResponseEntity<PaymentSnapshot> create(@CurrentUser PaymentActor actor,
            @RequestHeader("Idempotency-Key") String key, @Valid @RequestBody CreatePaymentRequest request) {
        var created = operations.create(actor, key, PaymentRequestMapper.data(request.data()));
        return ResponseEntity.created(URI.create("/api/v1/payments/" + created.id())).body(created);
    }

    @GetMapping
    public PaymentPage list(@CurrentUser PaymentActor actor, @RequestParam(required = false) PaymentState state,
            @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "50") int size) {
        return reads.list(actor, state, page, size);
    }

    @PostMapping("/uah")
    @ua.obs.payment.audit.AuditAttempt(action="PAYMENT_CREATED",operation="CREATE",resourceType="PAYMENT")
    public ResponseEntity<PaymentSnapshot> createUah(@CurrentUser PaymentActor actor,
            @RequestHeader("Idempotency-Key") String key, @RequestBody UahPaymentRequest request) {
        var created = operations.createUah(actor, key, request.data());
        return ResponseEntity.created(URI.create("/api/v1/payments/" + created.id())).body(created);
    }

    @GetMapping("/{paymentId}")
    public PaymentSnapshot get(@CurrentUser PaymentActor actor, @PathVariable UUID paymentId) {
        return reads.get(actor, paymentId);
    }

    @PutMapping("/{paymentId}")
    @ua.obs.payment.audit.AuditAttempt(action="PAYMENT_REPLACED",operation="UPDATE",resourceType="PAYMENT",resourceIndex=1)
    public PaymentSnapshot replace(@CurrentUser PaymentActor actor, @PathVariable UUID paymentId,
            @RequestHeader("Idempotency-Key") String key, @Valid @RequestBody ReplacePaymentRequest request) {
        return operations.replace(actor, key, paymentId, request.expectedRevision(), PaymentRequestMapper.data(request.data()));
    }

    @PostMapping("/{paymentId}/validate")
    public ValidationResult validate(@CurrentUser PaymentActor actor, @PathVariable UUID paymentId,
            @Valid @RequestBody PaymentRevisionRequest request) {
        return reads.validate(actor, paymentId, request.expectedRevision());
    }

    @PostMapping("/{paymentId}/ready")
    @ua.obs.payment.audit.AuditAttempt(action="PAYMENT_READY",operation="UPDATE",resourceType="PAYMENT",resourceIndex=1)
    public PaymentSnapshot ready(@CurrentUser PaymentActor actor, @PathVariable UUID paymentId,
            @RequestHeader("Idempotency-Key") String key, @Valid @RequestBody PaymentRevisionRequest request) {
        return operations.ready(actor, key, paymentId, request.expectedRevision());
    }

    @PostMapping("/{paymentId}/submit")
    @ua.obs.payment.audit.AuditAttempt(action="PAYMENT_SUBMITTED",operation="SUBMIT",resourceType="PAYMENT",resourceIndex=1)
    public PaymentSnapshot submit(@CurrentUser PaymentActor actor, @PathVariable UUID paymentId,
            @RequestHeader("Idempotency-Key") String key, @Valid @RequestBody PaymentRevisionRequest request) {
        return operations.submit(actor, key, paymentId, request.expectedRevision());
    }

    @PostMapping("/{paymentId}/cancel")
    @ua.obs.payment.audit.AuditAttempt(action="PAYMENT_CANCELLED",operation="CANCEL",resourceType="PAYMENT",resourceIndex=1)
    public PaymentSnapshot cancel(@CurrentUser PaymentActor actor, @PathVariable UUID paymentId,
            @RequestHeader("Idempotency-Key") String key, @Valid @RequestBody PaymentRevisionRequest request) {
        return operations.cancel(actor, key, paymentId, request.expectedRevision());
    }

    @PostMapping("/{paymentId}/retry")
    @ua.obs.payment.audit.AuditAttempt(action="PAYMENT_RETRIED",operation="SUBMIT",resourceType="PAYMENT",resourceIndex=1)
    public PaymentSnapshot retry(@CurrentUser PaymentActor actor, @PathVariable UUID paymentId,
            @RequestHeader("Idempotency-Key") String key, @Valid @RequestBody PaymentRevisionRequest request) {
        return operations.retry(actor, key, paymentId, request.expectedRevision());
    }

    @GetMapping("/{paymentId}/history")
    public List<PaymentHistory> history(@CurrentUser PaymentActor actor, @PathVariable UUID paymentId,
            @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "50") int size) {
        return reads.history(actor, paymentId, page, size);
    }
}
