package ua.obs.payment.domain;
import java.util.List;
public record PaymentBatchPage(List<PaymentBatch> items, int page, int size, boolean hasNext) {}
