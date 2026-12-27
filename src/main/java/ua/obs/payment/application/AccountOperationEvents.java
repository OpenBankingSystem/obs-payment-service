package ua.obs.payment.application;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ua.obs.payment.domain.AccountOperation;
import ua.obs.payment.persistence.AccountOperationEntity;
import ua.obs.payment.persistence.AccountOperationOutboxEntity;
import ua.obs.payment.persistence.AccountOperationOutboxRepository;
import ua.obs.payment.persistence.AccountOperationRepository;

/** Outbox of posted movements. Short transactions surround publication; the broker call happens outside them. */
@Service
@Transactional
public class AccountOperationEvents {
    public record Claim(UUID eventId, UUID leaseToken, AccountOperation operation) { }
    private static final Duration MAX_DELAY = Duration.ofMinutes(1);
    private final AccountOperationOutboxRepository outbox;
    private final AccountOperationRepository operations;
    private final Clock clock;

    public AccountOperationEvents(AccountOperationOutboxRepository outbox, AccountOperationRepository operations, Clock clock) {
        this.outbox = outbox; this.operations = operations; this.clock = clock;
    }

    /** The event commits or rolls back together with the movement. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void recorded(AccountOperation operation) {
        outbox.save(new AccountOperationOutboxEntity(operation.id(), clock.instant()));
    }

    public List<Claim> claim(int limit, Duration lease) {
        var now = clock.instant();
        var due = outbox.claimDue(now, limit);
        if (due.isEmpty()) return List.of();
        var movements = operations.findAllById(due.stream().map(AccountOperationOutboxEntity::getOperationId).toList()).stream()
                .map(AccountOperationEntity::snapshot).collect(Collectors.toMap(AccountOperation::id, Function.identity()));
        var token = UUID.randomUUID();
        due.forEach(row -> row.claim(token, now.plus(lease)));
        return due.stream().map(row -> new Claim(row.getId(), token, movements.get(row.getOperationId()))).toList();
    }

    /** Acknowledged events are done; the rest return to the queue. A row whose lease was lost belongs to another worker. */
    public void settle(List<Claim> claims, Set<UUID> acknowledged) {
        if (claims.isEmpty()) return;
        var now = clock.instant();
        var tokens = claims.stream().collect(Collectors.toMap(Claim::eventId, Claim::leaseToken));
        for (var row : outbox.lockByIds(tokens.keySet())) {
            if (!row.leasedBy(tokens.get(row.getId()), now)) continue;
            if (acknowledged.contains(row.getId())) row.published(now);
            else row.retry(now.plus(delay(row.getAttempts())));
        }
    }

    private static Duration delay(int attempts) {
        var delay = Duration.ofSeconds(1L << Math.min(6, Math.max(0, attempts - 1)));
        return delay.compareTo(MAX_DELAY) > 0 ? MAX_DELAY : delay;
    }
}
