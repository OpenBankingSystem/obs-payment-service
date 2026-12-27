package ua.obs.payment.persistence;
import java.util.*;
import org.springframework.data.domain.*;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.query.Param;
public interface PaymentBatchRepository extends JpaRepository<PaymentBatchEntity, UUID> {
    interface Total { String getState(); String getCurrency(); long getCount(); String getAmount(); }
    Optional<PaymentBatchEntity> findByIdAndClientId(UUID id, UUID clientId);
    Optional<PaymentBatchEntity> findByClientIdAndCreatedByAndRequestKey(UUID clientId, UUID createdBy, String requestKey);
    Slice<PaymentBatchEntity> findByClientIdOrderByCreatedAtDescIdDesc(UUID clientId, Pageable pageable);
    @Query(nativeQuery = true, value = "SELECT p.state AS state, p.instruction->>'currency' AS currency, count(*) AS count, coalesce(sum((p.instruction->>'amountMinor')::numeric),0)::text AS amount "
            + "FROM payment.batch_items i JOIN payment.payments p ON p.payment_id=i.payment_id WHERE i.batch_id=:id GROUP BY 1,2 ORDER BY 1,2")
    List<Total> totals(@Param("id") UUID id);
}
