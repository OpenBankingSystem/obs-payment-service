package ua.obs.payment.web;
import ua.obs.payment.domain.StandingOrderData;
/** expectedRevision is used only for a replacement. */
public record StandingOrderRequest(Long expectedRevision, String name, StandingOrderData data) {}
