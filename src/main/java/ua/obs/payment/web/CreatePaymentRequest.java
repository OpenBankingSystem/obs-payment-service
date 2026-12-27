package ua.obs.payment.web;

import jakarta.validation.constraints.NotNull;
import ua.obs.payment.domain.PaymentData;

public record CreatePaymentRequest(@NotNull PaymentData data) {}
