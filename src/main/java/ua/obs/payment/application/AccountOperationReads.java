package ua.obs.payment.application;

import jakarta.persistence.criteria.Predicate;
import java.util.ArrayList;
import java.util.UUID;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ua.obs.payment.domain.*;
import ua.obs.payment.integration.PaymentAccess;
import ua.obs.payment.integration.PaymentAccount;
import ua.obs.payment.persistence.AccountOperationEntity;
import ua.obs.payment.persistence.AccountOperationRepository;

@Service
@Transactional(readOnly = true)
public class AccountOperationReads {
    private final AccountOperationRepository operations;
    private final PaymentAccess access;

    public AccountOperationReads(AccountOperationRepository operations, PaymentAccess access) {
        this.operations = operations; this.access = access;
    }

    public AccountOperationPage list(PaymentActor actor, UUID accountId, AccountOperationFilter filter, int page, int size) {
        var account = account(actor, accountId);
        filter(filter);
        if (page < 0 || page > 10000 || size < 1 || size > 100) throw new PaymentProblem(400, "INVALID_PAGE");
        var pageable = PageRequest.of(page, size,
                Sort.by(Sort.Direction.DESC, "occurredAt").and(Sort.by(Sort.Direction.DESC, "id")));
        var result = operations.findBy(specification(actor.clientId(), account.id(), account.currency(), filter),
                query -> query.slice(pageable));
        return new AccountOperationPage(account.id(), account.currency(),
                result.stream().map(AccountOperationEntity::snapshot).toList(), page, size, result.hasNext());
    }

    public AccountOperationSummary summary(PaymentActor actor, UUID accountId, AccountOperationFilter filter) {
        var account = account(actor, accountId);
        filter(filter);
        var result = operations.summarize(actor.clientId(), account.id(), account.currency(), filter.direction().name(),
                filter.fromInclusive(), filter.toExclusive());
        var incoming = result.getIncomingMinor().toBigIntegerExact();
        var outgoing = result.getOutgoingMinor().toBigIntegerExact();
        return new AccountOperationSummary(account.id(), account.currency(), filter.direction(),
                result.getIncomingCount(), result.getOutgoingCount(), result.getIncomingCount() + result.getOutgoingCount(),
                incoming, outgoing, incoming.add(outgoing), incoming.subtract(outgoing));
    }

    private PaymentAccount account(PaymentActor actor, UUID accountId) {
        if (actor == null || actor.clientId() == null || actor.userId() == null || actor.profileId() == null)
            throw new PaymentProblem(401, "UNAUTHENTICATED");
        if (accountId == null) throw new PaymentProblem(400, "INVALID_ACCOUNT_ID");
        access.require(actor, "PAYMENTS_READ", "READ", accountId.toString());
        var account = access.readAccount(actor, accountId);
        if (account == null || !accountId.equals(account.id()) || account.currency() == null
                || !account.currency().matches("[A-Z]{3}")) throw new PaymentProblem(503, "INVALID_ACCOUNT_RESPONSE");
        return account;
    }

    private static void filter(AccountOperationFilter filter) {
        if (filter == null) throw new PaymentProblem(400, "INVALID_OPERATION_FILTER");
    }

    private static Specification<AccountOperationEntity> specification(UUID clientId, UUID accountId,
            String currency, AccountOperationFilter filter) {
        return (root, query, cb) -> {
            var predicates = new ArrayList<Predicate>();
            predicates.add(cb.equal(root.get("clientId"), clientId));
            predicates.add(cb.equal(root.get("accountId"), accountId));
            predicates.add(cb.equal(root.get("currency"), currency));
            if (filter.direction() != OperationDirection.ALL) predicates.add(cb.equal(root.get("direction"), filter.direction()));
            if (filter.fromInclusive() != null) predicates.add(cb.greaterThanOrEqualTo(root.get("occurredAt"), filter.fromInclusive()));
            if (filter.toExclusive() != null) predicates.add(cb.lessThan(root.get("occurredAt"), filter.toExclusive()));
            return cb.and(predicates.toArray(Predicate[]::new));
        };
    }
}
