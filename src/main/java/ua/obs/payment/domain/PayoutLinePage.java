package ua.obs.payment.domain;
import java.util.List;
public record PayoutLinePage(List<PayoutLine> lines, int page, int size, boolean hasNext) {}
