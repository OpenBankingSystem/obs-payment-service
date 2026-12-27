package ua.obs.payment.application;

import java.time.*;
import java.util.*;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ua.obs.payment.domain.*;
import ua.obs.payment.persistence.*;

/** Outgoing payments for the budget service, which has checked the person's rights. */
@Service
@Transactional(readOnly = true)
public class BudgetPayments {
    private static final int MAXIMUM = 2000, MAXIMUM_IDS = 500;
    private static final Duration POSTING_DELAY = Duration.ofDays(5);
    public record Item(UUID id, PaymentState state, PaymentData data) {}
    public record Result(List<Item> payments, boolean truncated) {}
    private final PaymentRepository payments;
    private final PaymentCodec codec;
    private final Clock clock;
    public BudgetPayments(PaymentRepository payments, PaymentCodec codec, Clock clock) { this.payments = payments; this.codec = codec; this.clock = clock; }

    public Result list(UUID clientId, Set<UUID> ids) {
        if (clientId == null || ids.size() > MAXIMUM_IDS) throw new PaymentProblem(400, "INVALID_REQUEST");
        var found = ids.isEmpty() ? payments.unposted(clientId, clock.instant().minus(POSTING_DELAY), Limit.of(MAXIMUM + 1)) : payments.findByClientIdAndIdIn(clientId, ids);
        boolean truncated = ids.isEmpty() && found.size() > MAXIMUM;
        return new Result((truncated ? found.subList(0, MAXIMUM) : found).stream().map(payment -> new Item(payment.getId(), payment.getState(), codec.data(payment.getInstruction())))
                .filter(item -> item.data().type() != PaymentType.INTERNAL).toList(), truncated);
    }
}
