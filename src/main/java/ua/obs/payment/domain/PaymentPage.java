package ua.obs.payment.domain;
import java.util.List;
public record PaymentPage(List<PaymentSnapshot> payments, int page, int size, boolean hasNext) {}
