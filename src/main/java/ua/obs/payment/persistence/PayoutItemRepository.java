package ua.obs.payment.persistence;

import java.util.*;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Slice;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.query.Param;
import ua.obs.payment.domain.PaymentState;

public interface PayoutItemRepository extends JpaRepository<PayoutItemEntity, UUID> {
    @Query("select i from PayoutItemEntity i join PaymentEntity p on p.id=i.paymentId where i.batchId=:batch and (:state is null or p.state=:state) order by i.position")
    Slice<PayoutItemEntity> lines(@Param("batch") UUID batchId, @Param("state") PaymentState state, Pageable pageable);
    List<PayoutItemEntity> findByReplacesIn(Collection<UUID> payments);
    /** Acts of these contractors that are paid or may still be paid. The outcome of a FAILED payment is unknown, so it counts. */
    @Query("select i from PayoutItemEntity i join PaymentEntity p on p.id=i.paymentId where i.contractorId in :contractors and i.actNumber in :acts "
            + "and p.state not in (ua.obs.payment.domain.PaymentState.CANCELLED, ua.obs.payment.domain.PaymentState.REJECTED)")
    List<PayoutItemEntity> settling(@Param("contractors") Collection<UUID> contractors, @Param("acts") Collection<String> acts);
    @Query(nativeQuery = true, value = "SELECT DISTINCT account FROM payment.beneficiaries WHERE client_id=:client AND account IN (:accounts) AND use_count>0")
    List<String> paidBefore(@Param("client") UUID clientId, @Param("accounts") Collection<String> accounts);
    @Query(nativeQuery = true, value = "SELECT DISTINCT p.instruction->'beneficiary'->>'account' FROM payment.payout_items i JOIN payment.payments p ON p.payment_id=i.payment_id WHERE i.batch_id=:batch AND p.instruction->'beneficiary'->>'account' IS NOT NULL")
    List<String> accounts(@Param("batch") UUID batchId);
}
