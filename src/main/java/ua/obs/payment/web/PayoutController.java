package ua.obs.payment.web;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.*;
import ua.obs.payment.application.Payouts;
import ua.obs.payment.audit.AuditAttempt;
import ua.obs.payment.domain.*;
import ua.obs.payment.integration.security.CurrentUser;

/** Creates the batch and shows what it settles; ready, submit and cancel are the ordinary batch commands. */
@RestController
@RequestMapping("/api/v1/payments/payouts")
public class PayoutController {
    private static final String KEY = "Idempotency-Key";
    private final Payouts payouts;
    public PayoutController(Payouts payouts) { this.payouts = payouts; }

    @PostMapping
    @AuditAttempt(action="PAYOUT_CREATED",operation="CREATE",resourceType="PAYMENT_BATCH")
    public PayoutReport create(@CurrentUser PaymentActor actor, @RequestHeader(value = KEY, required = false) String key, @RequestParam(defaultValue = "false") boolean dryRun, @RequestBody PayoutOrder order) {
        return payouts.create(actor, key, order, dryRun);
    }
    @PostMapping(path = "/import", consumes = {"text/csv", "application/octet-stream"})
    @AuditAttempt(action="PAYOUT_CREATED",operation="CREATE",resourceType="PAYMENT_BATCH")
    public PayoutReport importFile(@CurrentUser PaymentActor actor, @RequestHeader(value = KEY, required = false) String key, @RequestParam String name, @RequestParam UUID sourceAccountId,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate documentDate, @RequestParam String numberPrefix, @RequestParam(defaultValue = "false") boolean dryRun, @RequestBody byte[] content) {
        return payouts.importFile(actor, key, new PayoutOrder(name, sourceAccountId, documentDate, numberPrefix, List.of()), content, dryRun);
    }
    @GetMapping("/{id}")
    public Payout get(@CurrentUser PaymentActor actor, @PathVariable UUID id) { return payouts.get(actor, id); }

    @GetMapping("/{id}/lines")
    public PayoutLinePage lines(@CurrentUser PaymentActor actor, @PathVariable UUID id, @RequestParam(required = false) PaymentState state, @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "50") int size) {
        return payouts.lines(actor, id, state, page, size);
    }
    @PostMapping("/{id}/reissue")
    @AuditAttempt(action="PAYOUT_CREATED",operation="CREATE",resourceType="PAYMENT_BATCH",resourceIndex=2)
    public PayoutReport reissue(@CurrentUser PaymentActor actor, @RequestHeader(KEY) String key, @PathVariable UUID id, @RequestBody ReissuePayoutRequest request) {
        return payouts.reissue(actor, key, id, new PayoutOrder(request.name(), request.sourceAccountId(), request.documentDate(), request.numberPrefix(), List.of()), request.paymentIds());
    }
}
