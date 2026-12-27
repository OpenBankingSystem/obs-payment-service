package ua.obs.payment.persistence;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.*;
public interface IdempotencyRepository extends JpaRepository<IdempotencyEntity, UUID> {
    Optional<IdempotencyEntity> findByClientIdAndPrincipalAndRequestKey(UUID clientId, String principal, String requestKey);
}
