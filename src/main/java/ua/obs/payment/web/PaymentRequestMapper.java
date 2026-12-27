package ua.obs.payment.web;

import ua.obs.payment.domain.PaymentData;
import ua.obs.payment.domain.PaymentProblem;

public final class PaymentRequestMapper {
    private PaymentRequestMapper() {}

    public static PaymentData data(PaymentData data) {
        if (data == null || data.type() == null) throw new PaymentProblem(400, "INVALID_REQUEST");
        return data;
    }
}
