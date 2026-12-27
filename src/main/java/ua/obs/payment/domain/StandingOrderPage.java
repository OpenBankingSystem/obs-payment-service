package ua.obs.payment.domain;
import java.util.List;
public record StandingOrderPage(List<StandingOrder> items, int page, int size, boolean hasNext) {}
