package ua.obs.payment.web;

import java.time.LocalDate;
import java.util.UUID;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.*;
import ua.obs.payment.application.AccountOperationReads;
import ua.obs.payment.domain.*;
import ua.obs.payment.integration.security.CurrentUser;

@RestController
@RequestMapping("/api/v1/payments/accounts/{accountId}/operations")
public class AccountOperationController {
    private final AccountOperationReads reads;
    public AccountOperationController(AccountOperationReads reads) { this.reads = reads; }

    @GetMapping
    public AccountOperationPage list(@CurrentUser PaymentActor actor, @PathVariable UUID accountId,
            @RequestParam(defaultValue = "ALL") OperationDirection direction,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "50") int size) {
        return reads.list(actor, accountId, new AccountOperationFilter(direction, from, to), page, size);
    }

    @GetMapping("/summary")
    public AccountOperationSummaryResponse summary(@CurrentUser PaymentActor actor, @PathVariable UUID accountId,
            @RequestParam(defaultValue = "ALL") OperationDirection direction,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        return AccountOperationSummaryResponse.from(reads.summary(actor, accountId, new AccountOperationFilter(direction, from, to)));
    }
}
