package ua.obs.payment.persistence;
import java.util.*;
import org.springframework.data.domain.*;
import org.springframework.data.jpa.repository.JpaRepository;
public interface BatchItemRepository extends JpaRepository<BatchItemEntity, UUID> {
    boolean existsByPaymentIdIn(Collection<UUID> paymentIds);
    Slice<BatchItemEntity> findByBatchIdOrderByPosition(UUID batchId, Pageable pageable);
    List<BatchItemEntity> findByBatchIdAndPositionGreaterThanOrderByPosition(UUID batchId, int position, Pageable pageable);
}
