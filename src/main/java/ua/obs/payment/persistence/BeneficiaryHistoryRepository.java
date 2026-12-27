package ua.obs.payment.persistence;
import java.util.List;
import java.util.UUID;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
public interface BeneficiaryHistoryRepository extends JpaRepository<BeneficiaryHistoryEntity, UUID> {
    List<BeneficiaryHistoryEntity> findByClientIdAndBeneficiaryIdOrderByOccurredAtDescIdDesc(UUID clientId, UUID beneficiaryId, Pageable pageable);
}
