package ua.obs.payment.web;

import java.net.URI;
import java.util.Locale;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import ua.obs.payment.application.*;
import ua.obs.payment.domain.*;
import ua.obs.payment.integration.security.CurrentUser;

@RestController
@RequestMapping("/api/v1/payments/batches")
public class PaymentBatchController {
    private final PaymentBatches batches;
    private final PaymentBatchCommands commands;
    private final PaymentImports imports;
    public PaymentBatchController(PaymentBatches batches, PaymentBatchCommands commands, PaymentImports imports) { this.batches = batches; this.commands = commands; this.imports = imports; }

    @PostMapping(path = "/import", consumes = {"text/csv", "application/octet-stream"})
    @ua.obs.payment.audit.AuditAttempt(action="PAYMENT_BATCH_CREATED",operation="CREATE",resourceType="PAYMENT_BATCH")
    public PaymentImport importFile(@CurrentUser PaymentActor actor, @RequestHeader(value = "Idempotency-Key", required = false) String key, @RequestParam PaymentType type,
            @RequestParam String name, @RequestParam(defaultValue = "false") boolean dryRun, @RequestBody byte[] content) {
        return imports.run(actor, key, type, name, dryRun, content);
    }
    @PostMapping
    @ua.obs.payment.audit.AuditAttempt(action="PAYMENT_BATCH_CREATED",operation="CREATE",resourceType="PAYMENT_BATCH")
    public ResponseEntity<PaymentBatch> create(@CurrentUser PaymentActor actor, @RequestHeader("Idempotency-Key") String key, @RequestBody CreateBatchRequest request) {
        var created = batches.create(actor, key, request.name(), request.paymentIds());
        return ResponseEntity.created(URI.create("/api/v1/payments/batches/" + created.id())).body(created);
    }
    @GetMapping
    public PaymentBatchPage list(@CurrentUser PaymentActor actor, @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "50") int size) { return batches.list(actor, page, size); }

    @GetMapping("/{id}")
    public PaymentBatch get(@CurrentUser PaymentActor actor, @PathVariable UUID id) { return batches.get(actor, id); }

    @GetMapping("/{id}/payments")
    public PaymentPage payments(@CurrentUser PaymentActor actor, @PathVariable UUID id, @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "50") int size) {
        return batches.payments(actor, id, page, size);
    }
    @PostMapping("/{id}/{command:ready|submit|cancel}")
    public BatchStep run(@CurrentUser PaymentActor actor, @PathVariable UUID id, @PathVariable String command, @RequestParam(defaultValue = "0") int afterPosition) {
        return commands.run(actor, id, BatchCommand.valueOf(command.toUpperCase(Locale.ROOT)), afterPosition);
    }
}
