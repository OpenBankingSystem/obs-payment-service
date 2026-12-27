package ua.obs.payment.application;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ua.obs.payment.persistence.AdvisoryLockRepository;
/** Transaction-scoped PostgreSQL lock serializes receipt creation across service replicas. */
@Component
@Transactional(propagation = Propagation.MANDATORY)
public class RequestLocks {
    private final AdvisoryLockRepository repository;
    public RequestLocks(AdvisoryLockRepository repository) { this.repository = repository; }
    public void lock(String key) { repository.lockRequest(key); }
}
