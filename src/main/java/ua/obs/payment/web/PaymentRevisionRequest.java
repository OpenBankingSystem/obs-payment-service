package ua.obs.payment.web;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

public record PaymentRevisionRequest(@NotNull @Positive Long expectedRevision) {}
