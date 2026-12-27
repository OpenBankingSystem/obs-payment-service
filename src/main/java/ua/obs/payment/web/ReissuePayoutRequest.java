package ua.obs.payment.web;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
public record ReissuePayoutRequest(String name, UUID sourceAccountId, LocalDate documentDate, String numberPrefix, List<UUID> paymentIds) {}
