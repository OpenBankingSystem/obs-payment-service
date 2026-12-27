package ua.obs.payment.persistence;

import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import ua.obs.payment.domain.PayrollPaymentKind;

public interface PayrollDraftSourceRepository extends JpaRepository<PayrollDraftSourceEntity, UUID> {
    boolean existsByPaymentIdAndClientId(UUID paymentId, UUID clientId);
    boolean existsByPaymentIdAndClientIdAndWorkload(UUID paymentId, UUID clientId, String workload);
    boolean existsByClientIdAndWorkloadAndProjectIdAndRunIdAndLineIdAndKind(UUID clientId, String workload,
            UUID projectId, UUID runId, UUID lineId, PayrollPaymentKind kind);
}
