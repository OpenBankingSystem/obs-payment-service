package ua.obs.payment.application;

import java.time.Clock;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ua.obs.payment.domain.PaymentActor;
import ua.obs.payment.domain.PaymentProblem;
import ua.obs.payment.domain.PaymentSnapshot;
import ua.obs.payment.persistence.IdempotencyEntity;
import ua.obs.payment.persistence.IdempotencyRepository;

/** Serializes command receipts inside the same transaction as their business mutation. */
@Service
@Transactional(propagation = Propagation.MANDATORY)
public class PaymentRequests {
    private final IdempotencyRepository requests;
    private final PaymentCodec codec;
    private final RequestLocks locks;
    private final Clock clock;

    public PaymentRequests(IdempotencyRepository requests, PaymentCodec codec, RequestLocks locks, Clock clock) {
        this.requests = requests;
        this.codec = codec;
        this.locks = locks;
        this.clock = clock;
    }

    public PaymentSnapshot execute(PaymentActor actor, String key, Object command, Supplier<PaymentSnapshot> action) {
        return execute(actor.clientId(), "user:" + actor.userId(), key, command, action);
    }

    public PaymentSnapshot execute(UUID clientId, String principal, String key, Object command, Supplier<PaymentSnapshot> action) {
        requireKey(key);
        var fingerprint = codec.hash(command);
        locks.lock("payment-request:" + clientId + ":" + principal + ":" + key);
        var existing = requests.findByClientIdAndPrincipalAndRequestKey(clientId, principal, key);
        if (existing.isPresent()) {
            if (!existing.get().getFingerprint().equals(fingerprint)) throw new PaymentProblem(409, "IDEMPOTENCY_CONFLICT");
            return codec.snapshot(existing.get().getResponse());
        }
        var response = action.get();
        requests.save(new IdempotencyEntity(clientId, principal, key, fingerprint, codec.json(response), clock.instant()));
        return response;
    }

    static void requireKey(String key) {
        if (key == null || !key.matches("[A-Za-z0-9._:-]{1,128}")) throw new PaymentProblem(400, "INVALID_IDEMPOTENCY_KEY");
    }
}
