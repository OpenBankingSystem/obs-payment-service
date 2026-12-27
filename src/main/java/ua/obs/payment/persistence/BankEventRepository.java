package ua.obs.payment.persistence;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.*;
public interface BankEventRepository extends JpaRepository<BankEventEntity, UUID> {
    Optional<BankEventEntity> findByClientIdAndEventKey(UUID clientId, String key);
}
