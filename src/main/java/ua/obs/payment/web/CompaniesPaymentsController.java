package ua.obs.payment.web;

import java.util.List;
import org.springframework.web.bind.annotation.*;
import ua.obs.payment.application.CompaniesPayments;
import ua.obs.payment.domain.*;
import ua.obs.payment.integration.security.CurrentUser;

@RestController
@RequestMapping("/api/v1/payments/companies")
public class CompaniesPaymentsController {
    private final CompaniesPayments companies;
    public CompaniesPaymentsController(CompaniesPayments companies) { this.companies = companies; }

    @GetMapping
    public List<CompanyPayments> waiting(@CurrentUser PaymentActor actor) { return companies.waiting(actor); }
}
