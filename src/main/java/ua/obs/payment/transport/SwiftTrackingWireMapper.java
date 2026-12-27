package ua.obs.payment.transport;

import com.google.protobuf.Timestamp;
import java.time.Instant;
import ua.obs.payment.api.v1.*;
import ua.obs.payment.domain.PaymentProblem;
import ua.obs.payment.domain.SwiftTrackingCommand;

public final class SwiftTrackingWireMapper {
    private static final String STATUS = "SWIFT_TRACKING_STATUS_";
    private SwiftTrackingWireMapper() { }

    public static SwiftTrackingCommand command(RecordSwiftTrackingRequest value) {
        if (!value.hasReportedAt()) throw invalid();
        return new SwiftTrackingCommand(PaymentWireMapper.uuid(value.getClientId()), PaymentWireMapper.uuid(value.getPaymentId()),
                PaymentWireMapper.uuid(value.getUetr()), value.getEventId(), status(value.getStatus()),
                value.hasReasonCode() ? value.getReasonCode() : null, value.getAgentBic(),
                value.hasNextAgentBic() ? value.getNextAgentBic() : null,
                value.hasAmountMinor() ? value.getAmountMinor() : null, value.hasCurrency() ? value.getCurrency() : null,
                value.hasFeeMinor() ? value.getFeeMinor() : null, value.hasFeeCurrency() ? value.getFeeCurrency() : null,
                instant(value.getReportedAt()));
    }

    public static SwiftTracking tracking(ua.obs.payment.domain.SwiftTracking value) {
        var result = SwiftTracking.newBuilder().setPaymentId(value.paymentId().toString())
                .addAllEvents(value.events().stream().map(SwiftTrackingWireMapper::event).toList());
        if (value.uetr() != null) result.setUetr(value.uetr().toString());
        if (value.status() != null) result.setStatus(SwiftTrackingStatus.valueOf(STATUS + value.status().name()));
        return result.build();
    }

    public static SwiftTrackingEvent event(ua.obs.payment.domain.SwiftTrackingEvent value) {
        var result = SwiftTrackingEvent.newBuilder().setId(value.id().toString())
                .setStatus(SwiftTrackingStatus.valueOf(STATUS + value.status().name())).setAgentBic(value.agentBic())
                .setReportedAt(Timestamp.newBuilder().setSeconds(value.reportedAt().getEpochSecond()).setNanos(value.reportedAt().getNano()));
        if (value.reasonCode() != null) result.setReasonCode(value.reasonCode());
        if (value.nextAgentBic() != null) result.setNextAgentBic(value.nextAgentBic());
        if (value.amountMinor() != null) result.setAmountMinor(value.amountMinor()).setCurrency(value.currency());
        if (value.feeMinor() != null) result.setFeeMinor(value.feeMinor()).setFeeCurrency(value.feeCurrency());
        return result.build();
    }

    private static ua.obs.payment.domain.SwiftTrackingStatus status(SwiftTrackingStatus value) {
        if (value == SwiftTrackingStatus.SWIFT_TRACKING_STATUS_UNSPECIFIED || value == SwiftTrackingStatus.UNRECOGNIZED) throw invalid();
        return ua.obs.payment.domain.SwiftTrackingStatus.valueOf(value.name().substring(STATUS.length()));
    }
    private static Instant instant(Timestamp value) {
        if (value.getSeconds() < -62135596800L || value.getSeconds() > 253402300799L
                || value.getNanos() < 0 || value.getNanos() > 999999999) throw invalid();
        return Instant.ofEpochSecond(value.getSeconds(), value.getNanos());
    }
    private static PaymentProblem invalid() { return new PaymentProblem(400, "INVALID_SWIFT_TRACKING"); }
}
