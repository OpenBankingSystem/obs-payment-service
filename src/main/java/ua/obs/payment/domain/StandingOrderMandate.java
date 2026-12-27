package ua.obs.payment.domain;
import java.time.LocalDate;
import java.util.UUID;
/** The signed order that authorizes one scheduled payment. */
public record StandingOrderMandate(UUID orderId, long revision, String contentHash, int number, LocalDate nominalDate, StandingOrderData data) {}
