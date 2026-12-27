package ua.obs.payment.domain;
import java.util.List;
/** Where a SWIFT recipient is served; the names match SwiftDetails. */
public record BeneficiaryBank(String beneficiaryBic, String beneficiaryBankAddress, List<Correspondent> correspondents) {
    public BeneficiaryBank { correspondents = correspondents == null ? List.of() : List.copyOf(correspondents); }
}
