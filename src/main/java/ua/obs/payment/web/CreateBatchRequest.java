package ua.obs.payment.web;
import java.util.List;
import java.util.UUID;
public record CreateBatchRequest(String name, List<UUID> paymentIds) {}
