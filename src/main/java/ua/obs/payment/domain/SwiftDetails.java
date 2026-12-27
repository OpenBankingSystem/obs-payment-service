package ua.obs.payment.domain;
import java.util.List;
import java.util.UUID;
public record SwiftDetails(String beneficiaryBic, String beneficiaryBankAddress, String chargeBearer,
        UUID feeAccountId, String operationCode, List<Correspondent> correspondents) {
    public SwiftDetails { correspondents = correspondents == null ? List.of() : List.copyOf(correspondents); }
}
