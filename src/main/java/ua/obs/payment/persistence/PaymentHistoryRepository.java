package ua.obs.payment.persistence;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.*;
public interface PaymentHistoryRepository extends JpaRepository<PaymentHistoryEntity, UUID> {
    List<PaymentHistoryEntity> findByPaymentIdAndClientId(UUID paymentId, UUID clientId, Pageable page);
    org.springframework.data.domain.Slice<PaymentHistoryEntity> findSliceByPaymentIdAndClientId(UUID paymentId, UUID clientId, Pageable page);
}
