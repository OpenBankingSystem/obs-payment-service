package ua.obs.payment.transport;

import com.google.protobuf.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import ua.obs.payment.api.v1.*;
import ua.obs.payment.domain.AccountOperationCommand;
import ua.obs.payment.domain.AccountOperationFilter;
import ua.obs.payment.domain.OperationDirection;
import ua.obs.payment.domain.PaymentProblem;

public final class AccountOperationWireMapper {
    private AccountOperationWireMapper() { }

    public static AccountOperation operation(ua.obs.payment.domain.AccountOperation value) {
        var result = AccountOperation.newBuilder().setId(value.id().toString()).setClientId(value.clientId().toString())
                .setAccountId(value.accountId().toString()).setBankOperationId(value.bankOperationId())
                .setDirection(direction(value.direction())).setAmountMinor(value.amountMinor()).setCurrency(value.currency())
                .setOccurredAt(timestamp(value.occurredAt())).setRecordedAt(timestamp(value.recordedAt()));
        if (value.counterpartyIban() != null) result.setCounterpartyIban(value.counterpartyIban());
        if (value.counterpartyName() != null) result.setCounterpartyName(value.counterpartyName());
        if (value.purpose() != null) result.setPurpose(value.purpose());
        if (value.paymentId() != null) result.setPaymentId(value.paymentId().toString());
        if (value.bookingDate() != null) result.setBookingDate(value.bookingDate().toString());
        if (value.valueDate() != null) result.setValueDate(value.valueDate().toString());
        if (value.counterpartyTaxId() != null) result.setCounterpartyTaxId(value.counterpartyTaxId());
        if (value.documentNumber() != null) result.setDocumentNumber(value.documentNumber());
        return result.build();
    }

    /** Statement contract published to Kafka. */
    public static AccountOperationEvent event(java.util.UUID eventId, ua.obs.payment.domain.AccountOperation value) {
        var result = AccountOperationEvent.newBuilder().setSchemaVersion(1).setEventId(eventId.toString())
                .setOperationId(value.id().toString()).setClientId(value.clientId().toString())
                .setAccountId(value.accountId().toString()).setBankOperationId(value.bankOperationId())
                .setDirection(PostedDirection.valueOf("POSTED_DIRECTION_" + value.direction().name()))
                .setAmountMinor(value.amountMinor()).setCurrency(value.currency())
                .setOccurredAt(timestamp(value.occurredAt())).setRecordedAt(timestamp(value.recordedAt()));
        if (value.bookingDate() != null) result.setBookingDate(value.bookingDate().toString());
        if (value.valueDate() != null) result.setValueDate(value.valueDate().toString());
        if (value.counterpartyIban() != null) result.setCounterpartyIban(value.counterpartyIban());
        if (value.counterpartyName() != null) result.setCounterpartyName(value.counterpartyName());
        if (value.counterpartyTaxId() != null) result.setCounterpartyTaxId(value.counterpartyTaxId());
        if (value.purpose() != null) result.setPurpose(value.purpose());
        if (value.documentNumber() != null) result.setDocumentNumber(value.documentNumber());
        if (value.paymentId() != null) result.setPaymentId(value.paymentId().toString());
        return result.build();
    }

    public static AccountOperationPage page(ua.obs.payment.domain.AccountOperationPage value) {
        return AccountOperationPage.newBuilder().setAccountId(value.accountId().toString()).setCurrency(value.currency())
                .addAllOperations(value.operations().stream().map(AccountOperationWireMapper::operation).toList())
                .setPage(value.page()).setSize(value.size()).setHasNext(value.hasNext()).build();
    }

    public static AccountOperationSummary summary(ua.obs.payment.domain.AccountOperationSummary value) {
        return AccountOperationSummary.newBuilder().setAccountId(value.accountId().toString()).setCurrency(value.currency())
                .setDirection(direction(value.direction())).setIncomingCount(value.incomingCount()).setOutgoingCount(value.outgoingCount())
                .setTotalCount(value.totalCount()).setIncomingMinor(value.incomingMinor().toString())
                .setOutgoingMinor(value.outgoingMinor().toString()).setTotalMinor(value.totalMinor().toString())
                .setNetMinor(value.netMinor().toString()).build();
    }

    public static AccountOperationCommand command(RecordAccountOperationRequest value) {
        if (!value.hasOccurredAt()) throw invalid();
        return new AccountOperationCommand(PaymentWireMapper.uuid(value.getClientId()), PaymentWireMapper.uuid(value.getAccountId()),
                value.getBankOperationId(), direction(value.getDirection()), value.getAmountMinor(), value.getCurrency(),
                timestamp(value.getOccurredAt()), value.hasCounterpartyIban() ? value.getCounterpartyIban() : null,
                value.hasCounterpartyName() ? value.getCounterpartyName() : null, value.hasPurpose() ? value.getPurpose() : null,
                value.hasPaymentId() ? PaymentWireMapper.uuid(value.getPaymentId()) : null,
                value.hasBookingDate() ? date(value.getBookingDate()) : null, value.hasValueDate() ? date(value.getValueDate()) : null,
                value.hasCounterpartyTaxId() ? value.getCounterpartyTaxId() : null,
                value.hasDocumentNumber() ? value.getDocumentNumber() : null);
    }

    public static AccountOperationFilter filter(boolean hasDirection, AccountOperationDirection direction,
            String from, String to) {
        return new AccountOperationFilter(hasDirection ? direction(direction) : OperationDirection.ALL,
                from == null ? null : date(from), to == null ? null : date(to));
    }

    public static OperationDirection direction(AccountOperationDirection value) {
        return switch (value) {
            case ACCOUNT_OPERATION_DIRECTION_ALL -> OperationDirection.ALL;
            case ACCOUNT_OPERATION_DIRECTION_INCOMING -> OperationDirection.INCOMING;
            case ACCOUNT_OPERATION_DIRECTION_OUTGOING -> OperationDirection.OUTGOING;
            default -> throw invalid();
        };
    }

    private static AccountOperationDirection direction(OperationDirection value) {
        return AccountOperationDirection.valueOf("ACCOUNT_OPERATION_DIRECTION_" + value.name());
    }
    private static LocalDate date(String value) {
        try {
            var date = LocalDate.parse(value);
            if (!date.toString().equals(value)) throw invalid();
            return date;
        } catch (DateTimeParseException failure) { throw invalid(); }
    }
    private static Timestamp timestamp(Instant value) {
        return Timestamp.newBuilder().setSeconds(value.getEpochSecond()).setNanos(value.getNano()).build();
    }
    private static Instant timestamp(Timestamp value) {
        if (value.getSeconds() < -62135596800L || value.getSeconds() > 253402300799L
                || value.getNanos() < 0 || value.getNanos() > 999999999) throw invalid();
        return Instant.ofEpochSecond(value.getSeconds(), value.getNanos());
    }
    private static PaymentProblem invalid() { return new PaymentProblem(400, "INVALID_ACCOUNT_OPERATION"); }
}
