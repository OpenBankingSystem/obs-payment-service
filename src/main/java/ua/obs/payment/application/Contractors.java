package ua.obs.payment.application;

import java.time.Clock;
import java.util.*;
import java.util.stream.Collectors;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ua.obs.payment.domain.*;
import ua.obs.payment.integration.PaymentAccess;
import ua.obs.payment.persistence.*;

/** Sole proprietors and their contracts. People who may see payments see them; people who may create payments change them. */
@Service
@Transactional
public class Contractors {
    private static final int MAXIMUM_ROWS = 500;
    private static final Set<String> REQUIRED = Set.of("name", "taxid", "iban", "bankname", "contractnumber", "contractdate", "service"), KNOWN = Set.of("name", "taxid", "iban", "bankname",
            "contractnumber", "contractdate", "service", "amount", "vatrate");
    private final ContractorRepository contractors;
    private final PaymentAccess access;
    private final PaymentReferenceChecks reference;
    private final PaymentCodec codec;
    private final RequestLocks locks;
    private final Clock clock;
    private final ua.obs.payment.audit.ServiceAudit auditEvents;
    public Contractors(ContractorRepository contractors, PaymentAccess access, PaymentReferenceChecks reference, PaymentCodec codec, RequestLocks locks, Clock clock, ua.obs.payment.audit.ServiceAudit auditEvents) {
        this.contractors = contractors; this.access = access; this.reference = reference; this.codec = codec; this.locks = locks; this.clock = clock; this.auditEvents = auditEvents;
    }
    @Transactional(readOnly = true)
    public ContractorPage search(PaymentActor actor, String query, int page, int size) {
        PaymentAccessPolicy.require(access, actor, "PAYMENTS_READ", "READ", null);
        if (page < 0 || page > 10_000 || size < 1 || size > 100 || query != null && query.length() > 140) throw new PaymentProblem(400, "INVALID_PAGE");
        String text = query == null ? "" : query.strip().toLowerCase(Locale.ROOT).replaceAll("([!%_])", "!$1");
        var found = contractors.search(actor.clientId(), "%" + text + "%", PageRequest.of(page, size));
        return new ContractorPage(found.stream().map(entry -> entry.snapshot(codec.contractor(entry.getDetails()), null)).toList(), page, size, found.hasNext());
    }
    @Transactional(readOnly = true)
    public Contractor get(PaymentActor actor, UUID id) {
        PaymentAccessPolicy.require(access, actor, "PAYMENTS_READ", "READ", null);
        return contractors.find(actor.clientId(), List.of(id)).stream().findFirst().map(entry -> entry.snapshot(codec.contractor(entry.getDetails()), null)).orElseThrow(Contractors::missing);
    }
    @ua.obs.payment.audit.AuditAttempt(action="CONTRACTOR_CREATED", operation="CREATE", resourceType="CONTRACTOR")
    public Contractor create(PaymentActor actor, ContractorDetails requested) {
        write(actor); var details = checked(requested); var warnings = verify(details);
        lock(actor); free(actor, details, null);
        return changed(actor, contractors.saveAndFlush(new ContractorEntity(actor.clientId(), actor.userId(), details, codec.json(details), clock.instant())), details, warnings, "CREATE", "CONTRACTOR_CREATED");
    }
    @ua.obs.payment.audit.AuditAttempt(action="CONTRACTOR_REPLACED", operation="UPDATE", resourceType="CONTRACTOR", resourceIndex=1)
    public Contractor replace(PaymentActor actor, UUID id, long revision, ContractorDetails requested) {
        write(actor); var details = checked(requested); var warnings = verify(details);
        lock(actor); var entry = locked(actor, id, revision); free(actor, details, id);
        entry.replace(actor.userId(), codec.contractor(entry.getDetails()), details, codec.json(details), clock.instant());
        contractors.flush();
        return changed(actor, entry, details, warnings, "UPDATE", "CONTRACTOR_REPLACED");
    }
    @ua.obs.payment.audit.AuditAttempt(action="CONTRACTOR_DELETED", operation="DELETE", resourceType="CONTRACTOR", resourceIndex=1)
    public void delete(PaymentActor actor, UUID id, long revision) {
        write(actor); var entry = locked(actor, id, revision); entry.delete(actor.userId(), clock.instant());
        contractors.flush();
        changed(actor, entry, codec.contractor(entry.getDetails()), null, "DELETE", "CONTRACTOR_DELETED");
    }
    /** Correct new lines are saved, the rest is reported. An existing contract is never overwritten from a file, so repeating the file is safe. */
    @ua.obs.payment.audit.AuditAttempt(action="CONTRACTOR_CREATED", operation="CREATE", resourceType="CONTRACTOR")
    public ContractorImport importFile(PaymentActor actor, boolean dryRun, byte[] content) {
        write(actor);
        var table = PaymentImports.table(content, REQUIRED, KNOWN, MAXIMUM_ROWS);
        lock(actor);
        var taxIds = table.rows().stream().map(row -> row.get("taxid")).filter(Objects::nonNull).collect(Collectors.toSet());
        var known = taxIds.isEmpty() ? new HashSet<String>() : contractors.findByTaxIds(actor.clientId(), taxIds).stream()
                .map(entry -> entry.getTaxId() + "|" + entry.getContractNumber()).collect(Collectors.toCollection(HashSet::new));
        var rows = new ArrayList<ContractorImport.Row>();
        for (var row : table.rows()) {
            var issues = new ArrayList<ValidationIssue>(); List<ValidationIssue> warnings = List.of(); UUID id = null;
            var date = ImportedPayment.date(row, "contractdate", issues); var amount = ImportedPayment.amount(row.get("amount"), 2, issues);
            String vat = row.get("vatrate") == null ? null : row.get("vatrate").replace("%", "").strip();
            if (vat != null && !vat.matches("[0-9]{1,3}")) { issues.add(new ValidationIssue("vatrate", "INVALID_VAT_RATE")); vat = null; }
            var details = new ContractorDetails(row.get("name"), row.get("taxid"), row.get("iban"), row.get("bankname"), row.get("contractnumber"), date, row.get("service"), amount,
                    vat == null ? null : Integer.valueOf(vat)).normalized();
            for (var issue : details.validate()) if (!(issue.field().equals("contractDate") && !issues.isEmpty())) issues.add(issue);
            if (issues.isEmpty()) { var bank = reference.beneficiary(requisites(details)); issues.addAll(bank.issues()); warnings = bank.warnings(); }
            var status = !issues.isEmpty() ? ContractorImport.Status.INVALID : !known.add(details.taxId() + "|" + details.contractNumber()) ? ContractorImport.Status.DUPLICATE
                    : dryRun ? ContractorImport.Status.VALID : ContractorImport.Status.IMPORTED;
            if (status == ContractorImport.Status.IMPORTED) id = changed(actor, contractors.saveAndFlush(new ContractorEntity(actor.clientId(), actor.userId(), details, codec.json(details), clock.instant())),
                    details, warnings, "CREATE", "CONTRACTOR_CREATED").id();
            String name = details.name() == null || details.name().length() <= 140 ? details.name() : details.name().substring(0, 140);
            rows.add(new ContractorImport.Row(row.line(), name, status, id, List.copyOf(issues), warnings));
        }
        return new ContractorImport(dryRun, List.copyOf(rows));
    }
    @Transactional(readOnly = true)
    Map<UUID, ContractorDetails> details(PaymentActor actor, Collection<UUID> ids) {
        return ids.isEmpty() ? Map.of() : contractors.find(actor.clientId(), ids).stream().collect(Collectors.toMap(ContractorEntity::getId, entry -> codec.contractor(entry.getDetails())));
    }
    /** Contractor IDs by "tax number|contract number", and by the tax number alone when it has only one contract. */
    @Transactional(readOnly = true)
    Map<String, UUID> byTaxId(PaymentActor actor, Collection<String> taxIds) {
        var found = taxIds.isEmpty() ? List.<ContractorEntity>of() : contractors.findByTaxIds(actor.clientId(), taxIds); var result = new HashMap<String, UUID>();
        found.forEach(entry -> result.put(entry.getTaxId() + "|" + entry.getContractNumber(), entry.getId()));
        found.stream().collect(Collectors.groupingBy(ContractorEntity::getTaxId)).forEach((taxId, contracts) -> { if (contracts.size() == 1) result.put(taxId, contracts.getFirst().getId()); });
        return result;
    }

    static BeneficiaryDetails requisites(ContractorDetails value) {
        return new BeneficiaryDetails(PaymentType.DOMESTIC, new Party(value.iban(), value.name(), value.taxId(), UkrainianIban.bankCode(value.iban()), value.bankName(), "UA", null, "F", null, null), null);
    }
    private Contractor changed(PaymentActor actor, ContractorEntity entry, ContractorDetails details, List<ValidationIssue> warnings, String operation, String action) {
        contractors.record(entry.getId(), operation);
        auditEvents.success(action, operation, "CONTRACTOR", entry.getId(), entry.getRevision(), actor.clientId());
        return entry.snapshot(details, warnings);
    }
    private static ContractorDetails checked(ContractorDetails requested) {
        if (requested == null) throw new PaymentProblem(400, "INVALID_REQUEST");
        var details = requested.normalized(); var issues = details.validate();
        if (!issues.isEmpty()) throw new PaymentValidationProblem(issues);
        return details;
    }
    private List<ValidationIssue> verify(ContractorDetails details) {
        var result = reference.beneficiary(requisites(details));
        if (!result.issues().isEmpty()) throw new PaymentValidationProblem(result.issues());
        return result.warnings();
    }
    private void free(PaymentActor actor, ContractorDetails details, UUID except) {
        if (contractors.findByTaxIds(actor.clientId(), List.of(details.taxId())).stream().anyMatch(other -> other.getContractNumber().equals(details.contractNumber()) && !other.getId().equals(except)))
            throw new PaymentProblem(409, "CONTRACTOR_ALREADY_EXISTS");
    }
    private ContractorEntity locked(PaymentActor actor, UUID id, long revision) {
        var entry = contractors.lock(actor.clientId(), id).orElseThrow(Contractors::missing);
        if (entry.getRevision() != revision) throw new PaymentProblem(409, "REVISION_CONFLICT");
        return entry;
    }
    private void lock(PaymentActor actor) { locks.lock("contractors:" + actor.clientId()); }
    private void write(PaymentActor actor) { PaymentAccessPolicy.require(access, actor, "PAYMENTS_CREATE", "CREATE", null); }
    private static PaymentProblem missing() { return new PaymentProblem(404, "CONTRACTOR_NOT_FOUND"); }
}
