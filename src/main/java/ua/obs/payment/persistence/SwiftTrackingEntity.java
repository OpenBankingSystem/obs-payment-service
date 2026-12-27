package ua.obs.payment.persistence;

import jakarta.persistence.*;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import org.hibernate.annotations.ColumnDefault;
import org.hibernate.annotations.Generated;
import ua.obs.payment.domain.SwiftTrackingCommand;
import ua.obs.payment.domain.SwiftTrackingEvent;
import ua.obs.payment.domain.SwiftTrackingStatus;

@Entity
@Table(name = "swift_tracking_events", schema = "payment", uniqueConstraints = @UniqueConstraint(columnNames = {"client_id", "event_key"}))
public class SwiftTrackingEntity {
    @Id @Generated @ColumnDefault("uuidv7()") @Column(name = "tracking_id") private UUID id;
    @Column(name = "payment_id", nullable = false) private UUID paymentId;
    @Column(name = "client_id", nullable = false) private UUID clientId;
    @Column(name = "event_key", nullable = false, length = 128) private String eventKey;
    @Column(nullable = false, length = 64) private String fingerprint;
    @Column(nullable = false) private UUID uetr;
    @Enumerated(EnumType.STRING) @Column(nullable = false, length = 8) private SwiftTrackingStatus status;
    @Column(name = "reason_code", length = 8) private String reasonCode;
    @Column(name = "agent_bic", nullable = false, length = 11) private String agentBic;
    @Column(name = "next_agent_bic", length = 11) private String nextAgentBic;
    @Column(name = "amount_minor") private Long amountMinor;
    @Column(length = 3) private String currency;
    @Column(name = "fee_minor") private Long feeMinor;
    @Column(name = "fee_currency", length = 3) private String feeCurrency;
    @Column(name = "reported_at", nullable = false) private Instant reportedAt;
    @Column(name = "recorded_at", nullable = false) private Instant recordedAt;
    @Column(name = "recorded_by", nullable = false, length = 200) private String recordedBy;

    protected SwiftTrackingEntity() { }
    public SwiftTrackingEntity(SwiftTrackingCommand command, String fingerprint, Instant now, String workload) {
        paymentId = command.paymentId(); clientId = command.clientId(); eventKey = command.eventId(); this.fingerprint = fingerprint;
        uetr = command.uetr(); status = command.status(); reasonCode = command.reasonCode();
        agentBic = command.agentBic(); nextAgentBic = command.nextAgentBic();
        amountMinor = command.amountMinor(); currency = command.currency();
        feeMinor = command.feeMinor(); feeCurrency = command.feeCurrency();
        reportedAt = command.reportedAt().truncatedTo(ChronoUnit.MICROS); recordedAt = now; recordedBy = workload;
    }

    public String getFingerprint() { return fingerprint; }
    public SwiftTrackingEvent snapshot() {
        return new SwiftTrackingEvent(id, status, reasonCode, agentBic, nextAgentBic, amountMinor, currency, feeMinor, feeCurrency, reportedAt);
    }
}
