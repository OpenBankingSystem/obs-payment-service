package ua.obs.payment.transport;

import com.google.protobuf.Timestamp;
import java.time.Instant;
import java.util.UUID;
import ua.obs.payment.api.v1.BackofficeListPaymentsRequest;
import ua.obs.payment.api.v1.BackofficePaymentHistoryPage;
import ua.obs.payment.application.BackofficePaymentReads;
import ua.obs.payment.domain.PaymentProblem;

/** Validates the canonical identifiers and filter types of the employee contract. */
public final class BackofficePaymentWireMapper {
    private BackofficePaymentWireMapper() {}

    public static BackofficePaymentReads.Filter filter(BackofficeListPaymentsRequest request) {
        return new BackofficePaymentReads.Filter(request.hasClientId() ? identifier(request.getClientId()) : null,
                request.hasState() ? PaymentWireMapper.state(request.getState()) : null,
                request.hasType() ? PaymentWireMapper.type(request.getType()) : null,
                request.hasCurrency() ? request.getCurrency() : null,
                request.hasCreatedFrom() ? timestamp(request.getCreatedFrom()) : null,
                request.hasCreatedTo() ? timestamp(request.getCreatedTo()) : null);
    }

    public static BackofficePaymentHistoryPage history(BackofficePaymentReads.HistoryPage page) {
        return BackofficePaymentHistoryPage.newBuilder().addAllEvents(page.events().stream().map(PaymentWireMapper::history).toList())
                .setPage(page.page()).setSize(page.size()).setHasNext(page.hasNext()).build();
    }

    public static UUID identifier(String value) {
        try {
            UUID parsed = UUID.fromString(value);
            if (!parsed.toString().equals(value) || parsed.variant() != 2) throw invalid();
            return parsed;
        } catch (IllegalArgumentException | NullPointerException failure) { throw invalid(); }
    }

    private static Instant timestamp(Timestamp value) {
        if (value.getSeconds() < -62135596800L || value.getSeconds() > 253402300799L
                || value.getNanos() < 0 || value.getNanos() > 999999999) throw invalid();
        return Instant.ofEpochSecond(value.getSeconds(), value.getNanos());
    }

    private static PaymentProblem invalid() { return new PaymentProblem(400, "INVALID_REQUEST"); }
}
