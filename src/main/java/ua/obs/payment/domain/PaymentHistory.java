package ua.obs.payment.domain;
import java.time.Instant;
import java.util.UUID;
public record PaymentHistory(UUID id, PaymentState fromState, PaymentState toState, long revision,
                             String operation, String caller, String code, Instant occurredAt) {}
