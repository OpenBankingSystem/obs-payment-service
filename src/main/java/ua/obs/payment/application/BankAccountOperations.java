package ua.obs.payment.application;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Currency;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ua.obs.payment.domain.*;
import ua.obs.payment.integration.PaymentAccess;
import ua.obs.payment.persistence.AccountOperationEntity;
import ua.obs.payment.persistence.AccountOperationRepository;
import ua.obs.payment.persistence.PaymentRepository;

/** Only the separately allowlisted bank workload may call the transport write endpoint. */
@Service
@Transactional
public class BankAccountOperations {
    private static final Instant EARLIEST = Instant.parse("2000-01-01T00:00:00Z");
    private static final Duration MAX_CLOCK_SKEW = Duration.ofMinutes(5);
    private final ua.obs.payment.audit.ServiceAudit auditEvents;
    private final AccountOperationRepository operations;
    private final PaymentRepository payments;
    private final PaymentAccess access;
    private final PaymentCodec codec;
    private final RequestLocks locks;
    private final Clock clock;
    private final AccountOperationEvents events;

    public BankAccountOperations(AccountOperationRepository operations, PaymentRepository payments,
            PaymentAccess access, PaymentCodec codec, RequestLocks locks, Clock clock,
            ua.obs.payment.audit.ServiceAudit auditEvents, AccountOperationEvents events) {
        this.operations = operations; this.payments = payments; this.access = access;
        this.codec = codec; this.locks = locks; this.clock = clock;
        this.auditEvents = auditEvents; this.events = events;
    }

    @ua.obs.payment.audit.AuditAttempt(action="ACCOUNT_OPERATION_RECORDED", operation="CREATE", resourceType="ACCOUNT_OPERATION", callerIndex=1)
    public AccountOperation record(AccountOperationCommand command, String workload) {
        if (workload == null || workload.isBlank() || workload.length() > 200
                || workload.codePoints().anyMatch(Character::isISOControl))
            throw new PaymentProblem(401, "WORKLOAD_AUTHENTICATION_REQUIRED");
        validate(command);
        locks.lock("account-operation:" + command.clientId() + ":" + command.accountId() + ":" + command.bankOperationId());
        var fingerprint = codec.hash(command);
        var existing = operations.findByClientIdAndAccountIdAndBankOperationId(
                command.clientId(), command.accountId(), command.bankOperationId());
        if (existing.isPresent()) {
            if (!existing.get().getFingerprint().equals(fingerprint)) throw new PaymentProblem(409, "IDEMPOTENCY_CONFLICT");
            return existing.get().snapshot();
        }
        requirePublishable(command, clock.instant());
        access.requireOperationAccount(command.clientId(), command.accountId(), command.currency());
        if (command.paymentId() != null && !payments.existsByIdAndClientId(command.paymentId(), command.clientId()))
            throw new PaymentProblem(404, "PAYMENT_NOT_FOUND");
        var result=operations.saveAndFlush(new AccountOperationEntity(command, fingerprint, clock.instant(), workload)).snapshot();
        events.recorded(result);
        auditEvents.success(auditEvents.caller(workload,command.clientId()),"ACCOUNT_OPERATION_RECORDED","CREATE","ACCOUNT_OPERATION",result.id(),null);
        return result;
    }

    private static void validate(AccountOperationCommand command) {
        if (command == null || !identifier(command.clientId()) || !identifier(command.accountId())
                || (command.paymentId() != null && !identifier(command.paymentId()))) throw invalid();
        bounded(command.bankOperationId(), 255, true);
        if (command.direction() == null || command.direction() == OperationDirection.ALL || command.amountMinor() < 1
                || command.occurredAt() == null || command.occurredAt().getEpochSecond() < -62135596800L
                || command.occurredAt().getEpochSecond() > 253402300799L) throw invalid();
        if (command.currency() == null || !command.currency().matches("[A-Z]{3}")) throw invalid();
        try { Currency.getInstance(command.currency()); } catch (IllegalArgumentException failure) { throw invalid(); }
        bounded(command.counterpartyIban(), 34, false);
        bounded(command.counterpartyName(), 255, false);
        bounded(command.purpose(), 2048, false);
        bounded(command.counterpartyTaxId(), 20, false);
        bounded(command.documentNumber(), 64, false);
    }

    /**
     * Statements quarantine events outside their contract, which would silently lose a movement. New movements are
     * therefore refused here instead; replays of already stored ones are answered before this check.
     */
    private static void requirePublishable(AccountOperationCommand command, Instant now) {
        if (command.bankOperationId().codePoints().anyMatch(Character::isWhitespace)
                || command.occurredAt().isBefore(EARLIEST) || command.occurredAt().isAfter(now.plus(MAX_CLOCK_SKEW))
                || (command.counterpartyIban() != null && !command.counterpartyIban().matches("[A-Z0-9]{1,34}"))
                || (command.counterpartyTaxId() != null && !command.counterpartyTaxId().matches("[A-Za-z0-9]{1,20}"))
                || !statementDate(command.bookingDate()) || !statementDate(command.valueDate())) throw invalid();
    }
    private static boolean statementDate(LocalDate date) {
        return date == null || (!date.isBefore(LocalDate.of(2000, 1, 1)) && !date.isAfter(LocalDate.of(2149, 6, 6)));
    }

    private static boolean identifier(UUID id) { return id != null && id.variant() == 2; }
    private static void bounded(String value, int length, boolean required) {
        if ((required && value == null) || (value != null && (value.isBlank() || value.length() > length
                || value.codePoints().anyMatch(Character::isISOControl)))) throw invalid();
    }
    private static PaymentProblem invalid() { return new PaymentProblem(400, "INVALID_ACCOUNT_OPERATION"); }
}
