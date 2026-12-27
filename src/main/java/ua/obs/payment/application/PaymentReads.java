package ua.obs.payment.application;

import java.util.List;
import java.util.UUID;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ua.obs.payment.domain.*;
import ua.obs.payment.integration.PaymentAccess;
import ua.obs.payment.persistence.PaymentEntity;
import ua.obs.payment.persistence.PaymentHistoryEntity;
import ua.obs.payment.persistence.PaymentHistoryRepository;
import ua.obs.payment.persistence.PaymentRepository;

/** Corporate payment queries use snapshot reads and never take exclusive locks. */
@Service
@Transactional(readOnly = true)
public class PaymentReads {
    private final PaymentRepository payments;
    private final PaymentHistoryRepository history;
    private final PaymentAccess access;
    private final PaymentCodec codec;
    private final PaymentValidation validation;

    public PaymentReads(PaymentRepository payments, PaymentHistoryRepository history,
            PaymentAccess access, PaymentCodec codec, PaymentValidation validation) {
        this.payments = payments;
        this.history = history;
        this.access = access;
        this.codec = codec;
        this.validation = validation;
    }

    public PaymentSnapshot get(PaymentActor actor, UUID id) {
        PaymentAccessPolicy.require(access, actor, "PAYMENTS_READ", "READ", id);
        return codec.snapshot(found(actor.clientId(), id));
    }

    public PaymentPage list(PaymentActor actor, PaymentState state, int page, int size) {
        PaymentAccessPolicy.require(access, actor, "PAYMENTS_READ", "READ", null);
        var pageable = page(page, size, "createdAt");
        var result = state == null ? payments.findByClientId(actor.clientId(), pageable)
                : payments.findByClientIdAndState(actor.clientId(), state, pageable);
        return new PaymentPage(result.stream().map(codec::snapshot).toList(), page, size, result.hasNext());
    }

    public List<PaymentHistory> history(PaymentActor actor, UUID id, int page, int size) {
        PaymentAccessPolicy.require(access, actor, "PAYMENTS_READ", "READ", id);
        found(actor.clientId(), id);
        return history.findByPaymentIdAndClientId(id, actor.clientId(), page(page, size, "occurredAt"))
                .stream().map(PaymentHistoryEntity::snapshot).toList();
    }

    public ValidationResult validate(PaymentActor actor, UUID id, long revision) {
        PaymentAccessPolicy.require(access, actor, "PAYMENTS_CREATE", "CREATE", id);
        if (id == null) throw new PaymentProblem(400, "INVALID_PAYMENT_ID");
        if (revision < 1) throw new PaymentProblem(400, "INVALID_REVISION");
        var payment = found(actor.clientId(), id);
        if (payment.getRevision() != revision) throw new PaymentProblem(409, "REVISION_CONFLICT");
        return validation.validate(actor, codec.data(payment.getInstruction()));
    }

    private PaymentEntity found(UUID clientId, UUID id) {
        if (id == null) throw new PaymentProblem(400, "INVALID_PAYMENT_ID");
        return payments.findByIdAndClientId(id, clientId)
                .orElseThrow(() -> new PaymentProblem(404, "PAYMENT_NOT_FOUND"));
    }

    private static Pageable page(int page, int size, String sort) {
        if (page < 0 || page > 1_000_000 || size < 1 || size > 100) throw new PaymentProblem(400, "INVALID_PAGE");
        return PageRequest.of(page, size,
                Sort.by(Sort.Direction.DESC, sort).and(Sort.by(Sort.Direction.DESC, "id")));
    }
}
