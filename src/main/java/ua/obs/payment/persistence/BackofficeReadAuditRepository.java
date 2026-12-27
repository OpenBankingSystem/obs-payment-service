package ua.obs.payment.persistence;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
public interface BackofficeReadAuditRepository extends JpaRepository<BackofficeReadAudit, UUID> { }
