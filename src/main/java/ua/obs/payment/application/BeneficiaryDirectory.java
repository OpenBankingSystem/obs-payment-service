package ua.obs.payment.application;

import java.time.Clock;
import java.util.*;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ua.obs.payment.domain.*;
import ua.obs.payment.integration.PaymentAccess;
import ua.obs.payment.persistence.*;

/** The company's recipients. People who may see payments see them; people who may create payments change them. */
@Service
@Transactional
public class BeneficiaryDirectory {
    private final BeneficiaryRepository beneficiaries;
    private final BeneficiaryHistoryRepository history;
    private final PayrollDraftSourceRepository payroll;
    private final PaymentAccess access;
    private final PaymentReferenceChecks reference;
    private final PaymentCodec codec;
    private final Clock clock;
    private final ua.obs.payment.audit.ServiceAudit auditEvents;
    public BeneficiaryDirectory(BeneficiaryRepository beneficiaries, BeneficiaryHistoryRepository history, PayrollDraftSourceRepository payroll, PaymentAccess access,
            PaymentReferenceChecks reference, PaymentCodec codec, Clock clock, ua.obs.payment.audit.ServiceAudit auditEvents) {
        this.beneficiaries = beneficiaries; this.history = history; this.payroll = payroll; this.access = access;
        this.reference = reference; this.codec = codec; this.clock = clock; this.auditEvents = auditEvents;
    }
    @Transactional(readOnly = true)
    public BeneficiaryPage search(PaymentActor actor, String query, PaymentType type, int page, int size) {
        read(actor);
        if (page < 0 || page > 10_000 || size < 1 || size > 100 || query != null && query.length() > 140) throw new PaymentProblem(400, "INVALID_PAGE");
        String text = query == null ? "" : query.strip().toLowerCase(Locale.ROOT).replaceAll("([!%_])", "!$1");
        // An account is often pasted in groups of four characters.
        if (text.matches("[a-z]{2}[0-9]{2}[a-z0-9 ]+")) text = text.replace(" ", "");
        var found = beneficiaries.search(actor.clientId(), type, "%" + text + "%", PageRequest.of(page, size));
        return new BeneficiaryPage(found.getContent().stream().map(entry -> entry.snapshot(details(entry.getDetails()), null)).toList(), page, size, found.hasNext());
    }
    @Transactional(readOnly = true)
    public Beneficiary get(PaymentActor actor, UUID id) {
        read(actor);
        var entry = beneficiaries.find(actor.clientId(), id).orElseThrow(BeneficiaryDirectory::missing);
        return entry.snapshot(details(entry.getDetails()), null);
    }
    @Transactional(readOnly = true)
    public List<BeneficiaryChange> history(PaymentActor actor, UUID id, int page, int size) {
        get(actor, id);
        if (page < 0 || page > 10_000 || size < 1 || size > 100) throw new PaymentProblem(400, "INVALID_PAGE");
        return history.findByClientIdAndBeneficiaryIdOrderByOccurredAtDescIdDesc(actor.clientId(), id, PageRequest.of(page, size)).stream()
                .map(change -> change.snapshot(details(change.getDetails()))).toList();
    }
    @ua.obs.payment.audit.AuditAttempt(action="BENEFICIARY_CREATED", operation="CREATE", resourceType="BENEFICIARY")
    public Beneficiary create(PaymentActor actor, String label, BeneficiaryDetails requested) {
        write(actor);
        var details = checked(requested); var warnings = verify(details); free(actor, details, null);
        var now = clock.instant();
        var entry = beneficiaries.saveAndFlush(new BeneficiaryEntity(actor.clientId(), actor.userId(), BeneficiarySource.MANUAL, label(label), details, codec.json(details), now));
        return changed(actor, entry, details, warnings, "CREATE", "BENEFICIARY_CREATED");
    }
    @ua.obs.payment.audit.AuditAttempt(action="BENEFICIARY_REPLACED", operation="UPDATE", resourceType="BENEFICIARY", resourceIndex=1)
    public Beneficiary replace(PaymentActor actor, UUID id, long revision, String label, BeneficiaryDetails requested) {
        write(actor);
        var details = checked(requested); var warnings = verify(details);
        var entry = locked(actor, id, revision); free(actor, details, id);
        entry.replace(actor.userId(), label(label), details, codec.json(details), clock.instant());
        beneficiaries.flush();
        return changed(actor, entry, details, warnings, "UPDATE", "BENEFICIARY_REPLACED");
    }
    @ua.obs.payment.audit.AuditAttempt(action="BENEFICIARY_DELETED", operation="DELETE", resourceType="BENEFICIARY", resourceIndex=1)
    public void delete(PaymentActor actor, UUID id, long revision) {
        write(actor);
        var entry = locked(actor, id, revision); entry.delete(actor.userId(), clock.instant());
        beneficiaries.flush();
        changed(actor, entry, details(entry.getDetails()), null, "DELETE", "BENEFICIARY_DELETED");
    }
    /** Called in the transaction that records the bank's execution of a payment; must not be able to fail it. */
    void remember(PaymentEntity payment, PaymentData data) {
        var details = BeneficiaryDetails.of(data);
        // Salaries would fill the directory with employees' personal accounts.
        if (details == null || payroll.existsByPaymentIdAndClientId(payment.getId(), payment.getClientId())) return;
        String account = details.beneficiary().account(); var now = clock.instant();
        beneficiaries.remember(payment.getClientId(), details.type().name(), account, details.bic(), details.taxId(), codec.json(details),
                BeneficiaryEntity.searchText(null, details), payment.getCreatedBy(), now);
        beneficiaries.used(payment.getClientId(), account, details.bic(), details.taxId(), now);
    }

    private Beneficiary changed(PaymentActor actor, BeneficiaryEntity entry, BeneficiaryDetails details, List<ValidationIssue> warnings, String operation, String action) {
        history.save(new BeneficiaryHistoryEntity(actor.clientId(), entry, operation, actor.userId(), clock.instant()));
        auditEvents.success(action, operation, "BENEFICIARY", entry.getId(), entry.getRevision(), actor.clientId());
        return entry.snapshot(details, warnings);
    }
    private static BeneficiaryDetails checked(BeneficiaryDetails requested) {
        if (requested == null) throw new PaymentProblem(400, "INVALID_REQUEST");
        var details = requested.normalized(); var issues = details.validate();
        if (!issues.isEmpty()) throw new PaymentValidationProblem(issues);
        return details.type() == PaymentType.SWIFT ? details : new BeneficiaryDetails(details.type(), details.beneficiary(), null);
    }
    private List<ValidationIssue> verify(BeneficiaryDetails details) {
        var result = reference.beneficiary(details);
        if (!result.issues().isEmpty()) throw new PaymentValidationProblem(result.issues());
        return result.warnings();
    }
    private void free(PaymentActor actor, BeneficiaryDetails details, UUID except) {
        if (beneficiaries.taken(actor.clientId(), details.beneficiary().account(), details.bic(), details.taxId(), except))
            throw new PaymentProblem(409, "BENEFICIARY_ALREADY_EXISTS");
    }
    private BeneficiaryEntity locked(PaymentActor actor, UUID id, long revision) {
        var entry = beneficiaries.lock(actor.clientId(), id).orElseThrow(BeneficiaryDirectory::missing);
        if (entry.getRevision() != revision) throw new PaymentProblem(409, "REVISION_CONFLICT");
        return entry;
    }
    private static String label(String value) {
        if (value == null || value.isBlank()) return null;
        String text = value.strip();
        if (text.length() > 140 || text.codePoints().anyMatch(Character::isISOControl)) throw new PaymentProblem(400, "INVALID_LABEL");
        return text;
    }
    private BeneficiaryDetails details(String json) { return codec.beneficiary(json); }
    private void read(PaymentActor actor) { PaymentAccessPolicy.require(access, actor, "PAYMENTS_READ", "READ", null); }
    private void write(PaymentActor actor) { PaymentAccessPolicy.require(access, actor, "PAYMENTS_CREATE", "CREATE", null); }
    private static PaymentProblem missing() { return new PaymentProblem(404, "BENEFICIARY_NOT_FOUND"); }
}
