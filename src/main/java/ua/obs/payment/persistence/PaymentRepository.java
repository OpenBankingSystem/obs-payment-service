package ua.obs.payment.persistence;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.*;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.query.Param;
import ua.obs.payment.domain.PaymentState;
import java.util.*;
public interface PaymentRepository extends JpaRepository<PaymentEntity, UUID>, JpaSpecificationExecutor<PaymentEntity> {
    boolean existsByIdAndClientId(UUID id, UUID clientId);
    Optional<PaymentEntity> findByIdAndClientId(UUID id, UUID clientId);
    @Lock(LockModeType.PESSIMISTIC_WRITE) @Query("select p from PaymentEntity p where p.id=:id and p.clientId=:clientId")
    Optional<PaymentEntity> lock(@Param("id") UUID id, @Param("clientId") UUID clientId);
    @Lock(LockModeType.PESSIMISTIC_WRITE) @Query("select p from PaymentEntity p where p.id=:id")
    Optional<PaymentEntity> lockForDispatch(@Param("id") UUID id);
    @Query(nativeQuery = true, value = "SELECT (instruction->>'documentNumber') || '|' || (instruction->>'documentDate') FROM payment.payments "
            + "WHERE client_id=:client AND (instruction->>'documentNumber') IN (:numbers) AND state NOT IN ('CANCELLED','REJECTED') AND instruction->>'documentDate' IS NOT NULL")
    List<String> usedNumbers(@Param("client") UUID clientId, @Param("numbers") Collection<String> numbers);
    /** Signed payments without a bank posting. A posting may never name its payment, so an executed one is waited for only a few days. */
    @Query("select p from PaymentEntity p where p.clientId=:client and (p.state in (ua.obs.payment.domain.PaymentState.AUTHORIZED, ua.obs.payment.domain.PaymentState.UNDER_REVIEW, "
            + "ua.obs.payment.domain.PaymentState.QUEUED, ua.obs.payment.domain.PaymentState.SENDING, ua.obs.payment.domain.PaymentState.OUTCOME_UNKNOWN, ua.obs.payment.domain.PaymentState.IN_BANK) "
            + "or p.state=ua.obs.payment.domain.PaymentState.EXECUTED and p.updatedAt>:executedAfter) "
            + "and not exists (select 1 from AccountOperationEntity o where o.paymentId=p.id) order by p.id desc")
    List<PaymentEntity> unposted(@Param("client") UUID clientId, @Param("executedAfter") java.time.Instant executedAfter, Limit limit);
    List<PaymentEntity> findByClientIdAndIdIn(UUID clientId, Collection<UUID> ids);
    interface Waiting { UUID getClientId(); PaymentState getState(); long getCount(); }
    @Query("select p.clientId as clientId, p.state as state, count(p) as count from PaymentEntity p where p.clientId in :clients and p.state in :states group by p.clientId, p.state")
    List<Waiting> waiting(@Param("clients") Collection<UUID> clients, @Param("states") Collection<PaymentState> states);
    Slice<PaymentEntity> findByClientId(UUID clientId, Pageable pageable);
    Slice<PaymentEntity> findByClientIdAndState(UUID clientId, PaymentState state, Pageable pageable);
}
