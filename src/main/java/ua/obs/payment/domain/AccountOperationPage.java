package ua.obs.payment.domain;

import java.util.List;
import java.util.UUID;

public record AccountOperationPage(UUID accountId, String currency, List<AccountOperation> operations,
        int page, int size, boolean hasNext) { }
