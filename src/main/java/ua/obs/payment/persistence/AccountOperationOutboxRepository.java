package ua.obs.payment.persistence;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface AccountOperationOutboxRepository extends JpaRepository<AccountOperationOutboxEntity, UUID> {
    @Query(value = """
            select * from payment.account_operation_outbox
             where (state = 'PENDING' and available_at <= :now) or (state = 'LEASED' and lease_until <= :now)
             order by available_at, event_id limit :limit for update skip locked
            """, nativeQuery = true)
    List<AccountOperationOutboxEntity> claimDue(@Param("now") Instant now, @Param("limit") int limit);

    @Query(value = "select * from payment.account_operation_outbox where event_id in (:ids) order by event_id for update", nativeQuery = true)
    List<AccountOperationOutboxEntity> lockByIds(@Param("ids") Collection<UUID> ids);
}
