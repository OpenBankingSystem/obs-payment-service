package ua.obs.payment.persistence;
import java.time.Instant;
import java.util.*;
import org.springframework.data.domain.*;
import org.springframework.data.jpa.repository.*;
public interface StandingOrderRunRepository extends JpaRepository<StandingOrderRunEntity, UUID> {
    List<StandingOrderRunEntity> findTop50ByStateAndNextAttemptAtLessThanEqualOrderByNextAttemptAt(String state, Instant now);
    Slice<StandingOrderRunEntity> findByOrderIdOrderByNumberDesc(UUID orderId, Pageable pageable);
}
