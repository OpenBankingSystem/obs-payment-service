package ua.obs.payment.persistence;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;
import ua.obs.payment.domain.PayrollDraftCommand;
import ua.obs.payment.domain.PayrollPaymentKind;

@Entity
@Table(name = "payroll_draft_sources", schema = "payment")
public class PayrollDraftSourceEntity {
    @Id @Column(name = "payment_id") private UUID paymentId;
    @Column(name = "client_id", nullable = false) private UUID clientId;
    @Column(nullable = false, length = 200) private String workload;
    @Column(name = "source_project_id", nullable = false) private UUID projectId;
    @Column(name = "source_run_id", nullable = false) private UUID runId;
    @Column(name = "source_line_id", nullable = false) private UUID lineId;
    @Enumerated(EnumType.STRING) @Column(nullable = false, length = 24) private PayrollPaymentKind kind;
    @Column(name = "created_at", nullable = false) private Instant createdAt;

    protected PayrollDraftSourceEntity() { }
    public PayrollDraftSourceEntity(UUID paymentId, UUID clientId, String workload, PayrollDraftCommand command, Instant now) {
        this.paymentId = paymentId; this.clientId = clientId; this.workload = workload;
        projectId = command.projectId(); runId = command.runId(); lineId = command.lineId(); kind = command.kind(); createdAt = now;
    }
}
