package ua.obs.payment.persistence;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface AccountOperationRepository extends JpaRepository<AccountOperationEntity, UUID>,
        JpaSpecificationExecutor<AccountOperationEntity> {
    Optional<AccountOperationEntity> findByClientIdAndAccountIdAndBankOperationId(UUID clientId, UUID accountId, String bankOperationId);

    @Query(value = """
            select count(*) filter (where direction = 'INCOMING') as "incomingCount",
                   count(*) filter (where direction = 'OUTGOING') as "outgoingCount",
                   coalesce(sum(amount_minor) filter (where direction = 'INCOMING'), 0) as "incomingMinor",
                   coalesce(sum(amount_minor) filter (where direction = 'OUTGOING'), 0) as "outgoingMinor"
              from payment.account_operations
             where client_id = :clientId and account_id = :accountId and currency = :currency
               and (:direction = 'ALL' or direction = :direction)
               and (cast(:from as timestamptz) is null or occurred_at >= cast(:from as timestamptz))
               and (cast(:to as timestamptz) is null or occurred_at < cast(:to as timestamptz))
            """, nativeQuery = true)
    Totals summarize(@Param("clientId") UUID clientId, @Param("accountId") UUID accountId,
            @Param("currency") String currency, @Param("direction") String direction,
            @Param("from") Instant from, @Param("to") Instant to);

    interface Totals {
        long getIncomingCount();
        long getOutgoingCount();
        BigDecimal getIncomingMinor();
        BigDecimal getOutgoingMinor();
    }
}
