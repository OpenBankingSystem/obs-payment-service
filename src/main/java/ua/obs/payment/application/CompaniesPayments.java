package ua.obs.payment.application;

import java.util.*;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import ua.obs.payment.domain.*;
import ua.obs.payment.integration.PaymentAccess;
import ua.obs.payment.persistence.PaymentRepository;

/** What waits in every company of the person. A company where they may not see payments is left out. */
@Service
public class CompaniesPayments {
    private final PaymentAccess access;
    private final PaymentRepository payments;
    public CompaniesPayments(PaymentAccess access, PaymentRepository payments) { this.access = access; this.payments = payments; }

    public List<CompanyPayments> waiting(PaymentActor actor) {
        var visible = access.companies(actor).stream().filter(company -> readable(company.actor())).toList();
        if (visible.isEmpty()) return List.of();
        var counts = payments.waiting(visible.stream().map(company -> company.actor().clientId()).toList(), List.of(PaymentState.READY, PaymentState.AUTHORIZED, PaymentState.UNDER_REVIEW)).stream()
                .collect(Collectors.toMap(row -> row.getClientId() + ":" + row.getState(), PaymentRepository.Waiting::getCount));
        return visible.stream().map(company -> { var id = company.actor().clientId();
            return new CompanyPayments(id, company.name(), count(counts, id, PaymentState.READY), count(counts, id, PaymentState.AUTHORIZED), count(counts, id, PaymentState.UNDER_REVIEW)); }).toList();
    }
    private boolean readable(PaymentActor actor) {
        try { PaymentAccessPolicy.require(access, actor, "PAYMENTS_READ", "READ", null); return true; }
        catch (PaymentProblem denied) { if (denied.httpStatus() == 403) return false; throw denied; }
    }
    private static long count(Map<String, Long> counts, UUID company, PaymentState state) { return counts.getOrDefault(company + ":" + state, 0L); }
}
