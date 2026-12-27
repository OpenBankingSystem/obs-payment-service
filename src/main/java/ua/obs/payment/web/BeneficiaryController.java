package ua.obs.payment.web;

import java.net.URI;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import ua.obs.payment.application.BeneficiaryDirectory;
import ua.obs.payment.domain.*;
import ua.obs.payment.integration.security.CurrentUser;

@RestController
@RequestMapping("/api/v1/payments/beneficiaries")
public class BeneficiaryController {
    private final BeneficiaryDirectory directory;
    public BeneficiaryController(BeneficiaryDirectory directory) { this.directory = directory; }

    @GetMapping
    public BeneficiaryPage search(@CurrentUser PaymentActor actor, @RequestParam(required = false) String query, @RequestParam(required = false) PaymentType type,
            @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "50") int size) {
        return directory.search(actor, query, type, page, size);
    }
    @GetMapping("/{id}")
    public Beneficiary get(@CurrentUser PaymentActor actor, @PathVariable UUID id) { return directory.get(actor, id); }

    @GetMapping("/{id}/history")
    public List<BeneficiaryChange> history(@CurrentUser PaymentActor actor, @PathVariable UUID id,
            @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "50") int size) {
        return directory.history(actor, id, page, size);
    }
    @PostMapping
    @ua.obs.payment.audit.AuditAttempt(action="BENEFICIARY_CREATED",operation="CREATE",resourceType="BENEFICIARY")
    public ResponseEntity<Beneficiary> create(@CurrentUser PaymentActor actor, @RequestBody BeneficiaryRequest request) {
        var created = directory.create(actor, request.label(), request.details());
        return ResponseEntity.created(URI.create("/api/v1/payments/beneficiaries/" + created.id())).body(created);
    }
    @PutMapping("/{id}")
    @ua.obs.payment.audit.AuditAttempt(action="BENEFICIARY_REPLACED",operation="UPDATE",resourceType="BENEFICIARY",resourceIndex=1)
    public Beneficiary replace(@CurrentUser PaymentActor actor, @PathVariable UUID id, @RequestBody ReplaceBeneficiaryRequest request) {
        return directory.replace(actor, id, request.expectedRevision(), request.label(), request.details());
    }
    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @ua.obs.payment.audit.AuditAttempt(action="BENEFICIARY_DELETED",operation="DELETE",resourceType="BENEFICIARY",resourceIndex=1)
    public void delete(@CurrentUser PaymentActor actor, @PathVariable UUID id, @RequestParam long expectedRevision) {
        directory.delete(actor, id, expectedRevision);
    }
}
