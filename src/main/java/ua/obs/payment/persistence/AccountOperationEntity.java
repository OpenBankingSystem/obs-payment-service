package ua.obs.payment.persistence;

import jakarta.persistence.*;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import org.hibernate.annotations.ColumnDefault;
import org.hibernate.annotations.Generated;
import ua.obs.payment.domain.AccountOperation;
import ua.obs.payment.domain.AccountOperationCommand;
import ua.obs.payment.domain.OperationDirection;

@Entity
@Table(name = "account_operations", schema = "payment", uniqueConstraints = @UniqueConstraint(
        columnNames = {"client_id", "account_id", "bank_operation_id"}))
public class AccountOperationEntity {
    @Id @Generated @ColumnDefault("uuidv7()") @Column(name = "operation_id") private UUID id;
    @Column(name = "client_id", nullable = false) private UUID clientId;
    @Column(name = "account_id", nullable = false) private UUID accountId;
    @Column(name = "bank_operation_id", nullable = false, length = 255) private String bankOperationId;
    @Enumerated(EnumType.STRING) @Column(nullable = false, length = 8) private OperationDirection direction;
    @Column(name = "amount_minor", nullable = false) private long amountMinor;
    @Column(nullable = false, length = 3) private String currency;
    @Column(name = "occurred_at", nullable = false) private Instant occurredAt;
    @Column(name = "counterparty_iban", length = 34) private String counterpartyIban;
    @Column(name = "counterparty_name", length = 255) private String counterpartyName;
    @Column(length = 2048) private String purpose;
    @Column(name = "payment_id") private UUID paymentId;
    @Column(nullable = false, length = 64) private String fingerprint;
    @Column(name = "recorded_at", nullable = false) private Instant recordedAt;
    @Column(name = "recorded_by", nullable = false, length = 200) private String recordedBy;
    @Column(name = "booking_date") private LocalDate bookingDate;
    @Column(name = "value_date") private LocalDate valueDate;
    @Column(name = "counterparty_tax_id", length = 20) private String counterpartyTaxId;
    @Column(name = "document_number", length = 64) private String documentNumber;

    protected AccountOperationEntity() { }

    public AccountOperationEntity(AccountOperationCommand command, String fingerprint, Instant now, String workload) {
        clientId = command.clientId(); accountId = command.accountId(); bankOperationId = command.bankOperationId();
        direction = command.direction(); amountMinor = command.amountMinor(); currency = command.currency();
        // PostgreSQL timestamps retain microseconds. Normalize the first response to the persisted resolution.
        occurredAt = command.occurredAt().truncatedTo(ChronoUnit.MICROS);
        counterpartyIban = command.counterpartyIban(); counterpartyName = command.counterpartyName();
        purpose = command.purpose(); paymentId = command.paymentId(); this.fingerprint = fingerprint;
        recordedAt = now.truncatedTo(ChronoUnit.MICROS); recordedBy = workload;
        bookingDate = command.bookingDate(); valueDate = command.valueDate();
        counterpartyTaxId = command.counterpartyTaxId(); documentNumber = command.documentNumber();
    }

    public String getFingerprint() { return fingerprint; }
    public AccountOperation snapshot() {
        return new AccountOperation(id, clientId, accountId, bankOperationId, direction, amountMinor, currency,
                occurredAt, counterpartyIban, counterpartyName, purpose, paymentId, recordedAt,
                bookingDate, valueDate, counterpartyTaxId, documentNumber);
    }
}
