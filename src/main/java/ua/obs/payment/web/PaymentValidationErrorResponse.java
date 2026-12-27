package ua.obs.payment.web;

import java.util.List;
import ua.obs.payment.domain.ValidationIssue;

public record PaymentValidationErrorResponse(String code, List<ValidationIssue> issues) {}
