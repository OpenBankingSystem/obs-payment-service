package ua.obs.payment.application;

import jakarta.persistence.criteria.Predicate;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ua.obs.payment.domain.*;
import ua.obs.payment.persistence.*;

/** Separate employee read path: never creates a corporate PaymentActor or changes a payment. */
@Service
@Transactional
public class BackofficePaymentReads {
    private final PaymentRepository payments;
    private final PaymentHistoryRepository history;
    private final BackofficeReadAuditRepository audit;
    private final PaymentCodec codec;
    private final Clock clock;
    public BackofficePaymentReads(PaymentRepository payments, PaymentHistoryRepository history,
            BackofficeReadAuditRepository audit, PaymentCodec codec, Clock clock) {
        this.payments = payments; this.history = history; this.audit = audit; this.codec = codec; this.clock = clock;
    }
    public PaymentPage list(UUID employeeId, String workload, Filter filter, int page, int size) {
        actor(employeeId, workload);
        var pageable = page(page, size, "createdAt");
        if (filter == null || (filter.currency() != null && !filter.currency().matches("[A-Z]{3}|[0-9]{3}"))
                || (filter.from() != null && filter.to() != null && !filter.from().isBefore(filter.to())))
            throw new PaymentProblem(400, "INVALID_PAYMENT_FILTER");
        Specification<PaymentEntity> specification = (root, query, cb) -> {
            List<Predicate> predicates = new ArrayList<>();
            if (filter.clientId() != null) predicates.add(cb.equal(root.get("clientId"), filter.clientId()));
            if (filter.state() != null) predicates.add(cb.equal(root.get("state"), filter.state()));
            if (filter.type() != null) predicates.add(cb.equal(cb.function("jsonb_extract_path_text", String.class,
                    root.get("instruction"), cb.literal("type")), filter.type().name()));
            // Older signed payments may hold the numeric code of the same currency.
            if (filter.currency() != null) predicates.add(cb.function("jsonb_extract_path_text", String.class,
                    root.get("instruction"), cb.literal("currency")).in(PaymentRules.currencyCodes(filter.currency())));
            if (filter.from() != null) predicates.add(cb.greaterThanOrEqualTo(root.get("createdAt"), filter.from()));
            if (filter.to() != null) predicates.add(cb.lessThan(root.get("createdAt"), filter.to()));
            return cb.and(predicates.toArray(Predicate[]::new));
        };
        var result = payments.findBy(specification, query -> query.slice(pageable));
        record(employeeId, workload, "PAYMENTS_LIST", filter.clientId());
        return new PaymentPage(result.stream().map(codec::snapshot).toList(), page, size, result.hasNext());
    }
    public PaymentSnapshot read(UUID employeeId, String workload, UUID paymentId, UUID clientId) {
        actor(employeeId, workload);
        var payment = found(paymentId, clientId);
        record(employeeId, workload, "PAYMENT_READ", paymentId);
        return codec.snapshot(payment);
    }
    public HistoryPage history(UUID employeeId, String workload, UUID paymentId, UUID clientId, int page, int size) {
        actor(employeeId, workload);
        var pageable = page(page, size, "occurredAt");
        var payment = found(paymentId, clientId);
        var result = history.findSliceByPaymentIdAndClientId(paymentId, payment.getClientId(), pageable);
        record(employeeId, workload, "PAYMENT_HISTORY", paymentId);
        return new HistoryPage(result.stream().map(PaymentHistoryEntity::snapshot).toList(), page, size, result.hasNext());
    }
    private PaymentEntity found(UUID id, UUID clientId) {
        if (id == null) throw new PaymentProblem(400, "INVALID_PAYMENT_ID");
        return (clientId == null ? payments.findById(id) : payments.findByIdAndClientId(id, clientId))
                .orElseThrow(() -> new PaymentProblem(404, "PAYMENT_NOT_FOUND"));
    }
    private void record(UUID employeeId, String workload, String operation, UUID resourceId) {
        audit.save(new BackofficeReadAudit(employeeId, workload, operation, resourceId, clock.instant()));
    }
    private static void actor(UUID employeeId, String workload) {
        if (employeeId == null || employeeId.variant() != 2 || workload == null || workload.isBlank() || workload.length() > 200)
            throw new PaymentProblem(401, "WORKLOAD_AUTHENTICATION_REQUIRED");
    }
    private static PageRequest page(int page, int size, String sort) {
        if (page < 0 || page > 10000 || size < 1 || size > 100) throw new PaymentProblem(400, "INVALID_PAGE");
        return PageRequest.of(page, size, Sort.by(Sort.Direction.DESC, sort).and(Sort.by(Sort.Direction.DESC, "id")));
    }
    public record Filter(UUID clientId, PaymentState state, PaymentType type, String currency, Instant from, Instant to) { }
    public record HistoryPage(List<PaymentHistory> events, int page, int size, boolean hasNext) { }
}
