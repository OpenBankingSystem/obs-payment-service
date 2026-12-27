package ua.obs.payment.persistence;
import jakarta.persistence.*;
import java.time.LocalDate;
import java.util.*;
import org.springframework.data.domain.*;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
public interface StandingOrderRepository extends JpaRepository<StandingOrderEntity, UUID> {
    Optional<StandingOrderEntity> findByIdAndClientId(UUID id, UUID clientId);
    Optional<StandingOrderEntity> findByClientIdAndCreatedByAndRequestKey(UUID clientId, UUID createdBy, String requestKey);
    Slice<StandingOrderEntity> findByClientIdOrderByCreatedAtDescIdDesc(UUID clientId, Pageable pageable);
    @Lock(LockModeType.PESSIMISTIC_WRITE) @Query("select o from StandingOrderEntity o where o.id=:id and o.clientId=:client")
    Optional<StandingOrderEntity> lock(@Param("id") UUID id, @Param("client") UUID clientId);
    @Lock(LockModeType.PESSIMISTIC_WRITE) @QueryHints(@QueryHint(name = "jakarta.persistence.lock.timeout", value = "-2"))
    @Query("select o from StandingOrderEntity o where o.state=ua.obs.payment.domain.StandingOrderState.ACTIVE and o.nextDate<=:today order by o.nextDate, o.id")
    List<StandingOrderEntity> claimDue(@Param("today") LocalDate today, Pageable one);
}
