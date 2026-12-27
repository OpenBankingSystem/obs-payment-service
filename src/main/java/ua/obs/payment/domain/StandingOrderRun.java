package ua.obs.payment.domain;
import java.time.LocalDate;
import java.util.UUID;
/** waitingFor: why a created payment has not been sent yet. */
public record StandingOrderRun(int number, LocalDate nominalDate, UUID paymentId, PaymentState paymentState, String failureCode, String waitingFor) {}
