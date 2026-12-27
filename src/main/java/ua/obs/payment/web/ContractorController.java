package ua.obs.payment.web;

import java.net.URI;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import ua.obs.payment.application.Contractors;
import ua.obs.payment.audit.AuditAttempt;
import ua.obs.payment.domain.*;
import ua.obs.payment.integration.security.CurrentUser;

@RestController
@RequestMapping("/api/v1/payments/contractors")
public class ContractorController {
    private final Contractors contractors;
    public ContractorController(Contractors contractors) { this.contractors = contractors; }

    @GetMapping
    public ContractorPage search(@CurrentUser PaymentActor actor, @RequestParam(required = false) String query, @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "50") int size) {
        return contractors.search(actor, query, page, size);
    }
    @GetMapping("/{id}")
    public Contractor get(@CurrentUser PaymentActor actor, @PathVariable UUID id) { return contractors.get(actor, id); }

    @PostMapping
    @AuditAttempt(action="CONTRACTOR_CREATED",operation="CREATE",resourceType="CONTRACTOR")
    public ResponseEntity<Contractor> create(@CurrentUser PaymentActor actor, @RequestBody ContractorRequest request) {
        var created = contractors.create(actor, request.details());
        return ResponseEntity.created(URI.create("/api/v1/payments/contractors/" + created.id())).body(created);
    }
    @PostMapping(path = "/import", consumes = {"text/csv", "application/octet-stream"})
    @AuditAttempt(action="CONTRACTOR_CREATED",operation="CREATE",resourceType="CONTRACTOR")
    public ContractorImport importFile(@CurrentUser PaymentActor actor, @RequestParam(defaultValue = "false") boolean dryRun, @RequestBody byte[] content) { return contractors.importFile(actor, dryRun, content); }

    @PutMapping("/{id}")
    @AuditAttempt(action="CONTRACTOR_REPLACED",operation="UPDATE",resourceType="CONTRACTOR",resourceIndex=1)
    public Contractor replace(@CurrentUser PaymentActor actor, @PathVariable UUID id, @RequestBody ContractorRequest request) {
        return contractors.replace(actor, id, request.expectedRevision() == null ? 0 : request.expectedRevision(), request.details());
    }
    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @AuditAttempt(action="CONTRACTOR_DELETED",operation="DELETE",resourceType="CONTRACTOR",resourceIndex=1)
    public void delete(@CurrentUser PaymentActor actor, @PathVariable UUID id, @RequestParam long expectedRevision) { contractors.delete(actor, id, expectedRevision); }
}
