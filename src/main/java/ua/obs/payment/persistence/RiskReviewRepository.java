package ua.obs.payment.persistence;
import java.time.Instant;
import java.util.*;
import org.springframework.data.jpa.repository.JpaRepository;
public interface RiskReviewRepository extends JpaRepository<RiskReviewEntity, UUID> {
    List<RiskReviewEntity> findTop50ByResolvedAtIsNullAndNextCheckAtLessThanEqualOrderByNextCheckAt(Instant now);
}
