package ua.obs.payment.application;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;
import ua.obs.payment.domain.*;
import java.time.LocalDate;
import java.util.*;
import static org.assertj.core.api.Assertions.assertThat;
class PaymentCodecTest {
    private final PaymentCodec codec = new PaymentCodec(JsonMapper.builder().build());
    @Test void hashCoversAllNestedFieldsAndListOrderAndUsesUnambiguousBoundaries() {
        var first = instruction("ab", "c", List.of(new TaxInfo("101", "first"), new TaxInfo("102", "second")));
        var same = instruction("ab", "c", List.of(new TaxInfo("101", "first"), new TaxInfo("102", "second")));
        var boundaryChange = instruction("a", "bc", first.taxes());
        var listOrderChange = instruction("ab", "c", List.of(first.taxes().getLast(), first.taxes().getFirst()));
        assertThat(codec.hash(first)).matches("[0-9a-f]{64}").isEqualTo(codec.hash(same));
        assertThat(codec.hash(first)).isNotEqualTo(codec.hash(boundaryChange)).isNotEqualTo(codec.hash(listOrderChange));
        var taxAmountChange = instruction("ab", "c", List.of(new TaxInfo("101", "first", 5L, "notice", "type", "iban", "budget")));
        assertThat(codec.hash(first)).isNotEqualTo(codec.hash(taxAmountChange));
    }
    @Test void optionalMetadataPreservesLegacySignedContentHashAndChangesWhenPresent() {
        PaymentData legacy = instruction("LEGACY", "Legacy payment", List.of());
        assertThat(codec.hash(legacy)).isEqualTo("71107a3d3d65ba86df93cc502f7830860f2dfe9074843e28d20e5e4e31e4e612");
        PaymentData enriched = new PaymentData(legacy.type(), legacy.sourceAccountId(), legacy.destinationAccountId(),
                legacy.documentNumber(), legacy.documentDate(), legacy.valueDate(), legacy.amountMinor(), legacy.currency(),
                legacy.purpose(), legacy.beneficiary(), legacy.taxes(), legacy.actualPayer(), legacy.actualBeneficiary(),
                legacy.swift(), new RegulatoryDetails(new PurposeDetails("primary purpose", "DOC-1", legacy.documentDate(), null), null, List.of()));
        assertThat(codec.hash(enriched)).isNotEqualTo(codec.hash(legacy));
    }
    @Test void statementDetailsPreserveFingerprintsOfEarlierMovementsAndChangeWhenPresent() {
        assertThat(codec.hash(movement(null, null, null, null))).isEqualTo("a69f9ef2f88c5da85fd77c91daa8b7948ddb9baaddc56bf25c3e8ae017dee8fe");
        var date = LocalDate.of(2026, 10, 11);
        assertThat(List.of(codec.hash(movement(null, null, null, null)), codec.hash(movement(date, null, null, null)),
                codec.hash(movement(null, date, null, null)), codec.hash(movement(null, null, "12345678", null)),
                codec.hash(movement(null, null, null, "12345678")))).doesNotHaveDuplicates();
    }
    private static AccountOperationCommand movement(LocalDate booking, LocalDate value, String taxId, String document) {
        return new AccountOperationCommand(UUID.fromString("01991df1-1000-7000-8000-000000000003"),
                UUID.fromString("01991df1-1000-7000-8000-000000000005"), "bank-1", OperationDirection.INCOMING, 12345L, "UAH",
                java.time.Instant.parse("2026-10-11T09:00:00Z"), null, "Counterparty", "Posted movement", null, booking, value, taxId, document);
    }
    @Test void nullAndLiteralNullRemainDifferent() {
        assertThat(codec.hash(instruction(null, null, List.of()))).isNotEqualTo(codec.hash(instruction("null", "null", List.of())));
    }
    private static PaymentData instruction(String number, String purpose, List<TaxInfo> taxes) { return new PaymentData(PaymentType.DOMESTIC,
            UUID.fromString("01991df1-1000-7000-8000-000000000001"), null, number, LocalDate.of(2026,10,8), LocalDate.of(2026,10,8), 100L, "UAH", purpose, null, taxes, null, null, null); }
}
