package ua.obs.payment.web;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import ua.obs.payment.domain.PaymentData;

public record ReplacePaymentRequest(@NotNull @Positive Long expectedRevision, @NotNull PaymentData data) {}
