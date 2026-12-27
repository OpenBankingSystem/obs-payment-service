package ua.obs.payment.persistence;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.query.Param;
import java.time.Instant;
import java.util.*;
public interface DispatchOutboxRepository extends JpaRepository<DispatchOutboxEntity, UUID> {
    @Query(value = "select * from payment.dispatch_outbox where (state='PENDING' and available_at<=:now) or (state='LEASED' and lease_until<=:now) order by available_at,dispatch_id limit 1 for update skip locked", nativeQuery = true)
    Optional<DispatchOutboxEntity> claimDue(@Param("now") Instant now);
    @Query(value = "select * from payment.dispatch_outbox where payment_id=:paymentId for update", nativeQuery = true)
    Optional<DispatchOutboxEntity> lockByPaymentId(@Param("paymentId") UUID paymentId);
}
