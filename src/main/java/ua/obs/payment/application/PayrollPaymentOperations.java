package ua.obs.payment.application;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ua.obs.payment.domain.PaymentData;
import ua.obs.payment.domain.PaymentProblem;
import ua.obs.payment.domain.PaymentRules;
import ua.obs.payment.domain.PaymentSnapshot;
import ua.obs.payment.domain.PaymentType;
import ua.obs.payment.domain.PayrollDraftCommand;
import ua.obs.payment.domain.ValidationIssue;
import ua.obs.payment.integration.PaymentAccess;
import ua.obs.payment.persistence.PaymentEntity;
import ua.obs.payment.persistence.PaymentHistoryEntity;
import ua.obs.payment.persistence.PaymentHistoryRepository;
import ua.obs.payment.persistence.PaymentRepository;
import ua.obs.payment.persistence.PayrollDraftSourceEntity;
import ua.obs.payment.persistence.PayrollDraftSourceRepository;

/** Payroll may create drafts. Existing readiness, signing and submission rules remain authoritative. */
@Service
@Transactional
public class PayrollPaymentOperations {
    private final ua.obs.payment.audit.ServiceAudit auditEvents;
    private final PaymentRepository payments;
    private final PaymentHistoryRepository history;
    private final PaymentRequests requests;
    private final PayrollDraftSourceRepository sources;
    private final PaymentAccess access;
    private final PaymentCodec codec;
    private final RequestLocks locks;
    private final Clock clock;

    public PayrollPaymentOperations(PaymentRepository payments, PaymentHistoryRepository history,
            PaymentRequests requests, PayrollDraftSourceRepository sources, PaymentAccess access,
            PaymentCodec codec, RequestLocks locks, Clock clock, ua.obs.payment.audit.ServiceAudit auditEvents) {
        this.payments = payments; this.history = history; this.requests = requests; this.sources = sources;
        this.access = access; this.codec = codec; this.locks = locks; this.clock = clock;
        this.auditEvents = auditEvents;
    }

    @ua.obs.payment.audit.AuditAttempt(action="PAYROLL_PAYMENT_CREATED", operation="CREATE", resourceType="PAYMENT", clientIndex=0, callerIndex=1)
    public PaymentSnapshot create(UUID clientId, String workload, String key, PayrollDraftCommand command) {
        owner(clientId, workload);
        try {
            if (key == null || !UUID.fromString(key).toString().equals(key)) throw invalid();
        } catch (IllegalArgumentException exception) { throw invalid(); }
        if (command == null || command.projectId() == null || command.runId() == null
                || command.lineId() == null || command.kind() == null) throw invalid();
        PaymentData data = command.data();
        if (data == null || data.type() != PaymentType.DOMESTIC || !"UAH".equals(data.currency())
                || data.sourceAccountId() == null || data.amountMinor() == null || data.amountMinor() < 1
                || data.documentDate() == null || data.valueDate() == null || data.beneficiary() == null
                || data.beneficiary().name() == null || data.beneficiary().taxId() == null
                || !PaymentRules.validUkrainianIban(data.beneficiary().account())
                || data.purpose() == null || data.documentNumber() == null) throw invalid();
        List<ValidationIssue> issues = PaymentRules.validate(data, true);
        if (!issues.isEmpty()) throw new PaymentValidationProblem(issues);
        String principal = "workload:" + workload;
        return requests.execute(clientId, principal, key, command, () -> {
            locks.lock("payroll-source:" + clientId + ":" + workload + ":" + command.projectId() + ":"
                    + command.runId() + ":" + command.lineId() + ":" + command.kind());
            if (sources.existsByClientIdAndWorkloadAndProjectIdAndRunIdAndLineIdAndKind(clientId, workload,
                    command.projectId(), command.runId(), command.lineId(), command.kind()))
                throw new PaymentProblem(409, "PAYROLL_SOURCE_ALREADY_EXISTS");
            access.requirePayrollSource(clientId, data.sourceAccountId());
            Instant now = clock.instant();
            UUID machinePrincipal = UUID.nameUUIDFromBytes(workload.getBytes(StandardCharsets.UTF_8));
            PaymentEntity payment = payments.saveAndFlush(new PaymentEntity(clientId, machinePrincipal,
                    codec.json(data), codec.hash(data), now));
            sources.save(new PayrollDraftSourceEntity(payment.getId(), clientId, workload, command, now));
            history.save(new PaymentHistoryEntity(payment, null, "PAYROLL_CREATE_DRAFT", workload, command.kind().name(), now));
            auditEvents.success(auditEvents.caller(workload,clientId),"PAYROLL_PAYMENT_CREATED","CREATE","PAYMENT",payment.getId(),payment.getRevision());
            return codec.snapshot(payment);
        });
    }

    @Transactional(readOnly = true)
    public PaymentSnapshot read(UUID clientId, UUID paymentId, String workload) {
        owner(clientId, workload);
        if (paymentId == null) throw invalid();
        if (!sources.existsByPaymentIdAndClientIdAndWorkload(paymentId, clientId, workload))
            throw new PaymentProblem(404, "PAYMENT_NOT_FOUND");
        return payments.findByIdAndClientId(paymentId, clientId).map(codec::snapshot)
                .orElseThrow(() -> new PaymentProblem(404, "PAYMENT_NOT_FOUND"));
    }

    private static void owner(UUID clientId, String workload) {
        if (clientId == null || workload == null || workload.isBlank() || workload.length() > 200)
            throw new PaymentProblem(401, "WORKLOAD_AUTHENTICATION_REQUIRED");
    }
    private static PaymentProblem invalid() { return new PaymentProblem(400, "INVALID_PAYROLL_DRAFT"); }
}
