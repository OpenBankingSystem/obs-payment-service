package ua.obs.payment.persistence;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;
import org.hibernate.annotations.ColumnDefault;
import org.hibernate.annotations.Generated;

@Entity
@Table(name = "backoffice_read_audit", schema = "payment")
public class BackofficeReadAudit {
    @Id @Generated @ColumnDefault("uuidv7()") @Column(name = "event_id") private UUID id;
    @Column(name = "employee_id", nullable = false) private UUID employeeId;
    @Column(nullable = false, length = 200) private String workload;
    @Column(nullable = false, length = 32) private String operation;
    @Column(name = "resource_id") private UUID resourceId;
    @Column(name = "occurred_at", nullable = false) private Instant occurredAt;
    protected BackofficeReadAudit() { }
    public BackofficeReadAudit(UUID employeeId, String workload, String operation, UUID resourceId, Instant occurredAt) {
        this.employeeId = employeeId; this.workload = workload; this.operation = operation;
        this.resourceId = resourceId; this.occurredAt = occurredAt;
    }
}
