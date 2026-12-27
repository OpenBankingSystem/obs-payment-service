package ua.obs.payment.transport;

import ua.obs.payment.api.v1.*;

/** Only complete orders are mapped: drafts never leave the service. */
public final class StandingOrderWireMapper {
    private StandingOrderWireMapper() {}
    public static StandingOrderData data(ua.obs.payment.domain.StandingOrderData value) {
        var schedule = value.schedule();
        return StandingOrderData.newBuilder().setPayment(PaymentWireMapper.data(value.payment())).setSchedule(StandingOrderSchedule.newBuilder()
                .setCadence(Cadence.valueOf("CADENCE_" + schedule.cadence().name())).setInterval(schedule.interval()).setStartDate(schedule.startDate().toString())
                .setEndDate(schedule.endDate().toString()).setNonWorkingDay(NonWorkingDayRule.valueOf("NON_WORKING_DAY_RULE_" + schedule.nonWorkingDay().name()))).build();
    }
    static StandingOrder order(ua.obs.payment.domain.StandingOrder value, String reference) {
        if (value.state() == ua.obs.payment.domain.StandingOrderState.DRAFT) throw new ua.obs.payment.domain.PaymentProblem(409, "INVALID_PAYMENT_STATE");
        var result = StandingOrder.newBuilder().setId(value.id().toString()).setClientId(value.clientId().toString()).setRevision(value.revision())
                .setState(StandingOrderState.valueOf("STANDING_ORDER_STATE_" + value.state().name())).setContentHash(value.contentHash()).setData(data(value.data()));
        if (reference != null) result.setAuthorizationReference(reference);
        return result.build();
    }
}
