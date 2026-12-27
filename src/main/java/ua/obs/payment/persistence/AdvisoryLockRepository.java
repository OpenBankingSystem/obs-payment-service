package ua.obs.payment.persistence;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;
import java.util.UUID;
public interface AdvisoryLockRepository extends Repository<IdempotencyEntity, UUID> {
    @Query(value = "select 1 from pg_advisory_xact_lock(hashtextextended(:key, 0))", nativeQuery = true)
    int lockRequest(@Param("key") String key);
}
