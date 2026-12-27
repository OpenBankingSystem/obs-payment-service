package ua.obs.payment.persistence;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface SwiftTrackingRepository extends JpaRepository<SwiftTrackingEntity, UUID> {
    Optional<SwiftTrackingEntity> findByClientIdAndEventKey(UUID clientId, String eventKey);
    List<SwiftTrackingEntity> findTop200ByClientIdAndPaymentIdOrderByReportedAtDescIdDesc(UUID clientId, UUID paymentId);
}
