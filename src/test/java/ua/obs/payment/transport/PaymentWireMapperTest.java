package ua.obs.payment.transport;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import ua.obs.payment.api.v1.ForeignTradeDetails;
import ua.obs.payment.api.v1.PaymentData;
import ua.obs.payment.api.v1.PaymentType;
import ua.obs.payment.api.v1.PurposeDetails;
import ua.obs.payment.api.v1.RegulatoryDetails;
import ua.obs.payment.api.v1.SupportingDocument;
import ua.obs.payment.api.v1.VatInfo;
import ua.obs.payment.domain.PaymentProblem;

class PaymentWireMapperTest {
    @Test void domesticFormPreservesExplicitFalseZeroAndMissingFields() {
        var wire = PaymentData.newBuilder().setType(PaymentType.PAYMENT_TYPE_DOMESTIC)
                .setDomestic(ua.obs.payment.api.v1.DomesticDetails.newBuilder()
                        .setCategory(ua.obs.payment.api.v1.PaymentCategory.PAYMENT_CATEGORY_COUNTERPARTY)
                        .setTransferPriority(ua.obs.payment.api.v1.TransferPriority.TRANSFER_PRIORITY_URGENT)
                        .setCurrencyCode("980").setVatIncluded(false).setVatRatePercent(0).setVatAmountMinor(0)).build();
        assertThat(PaymentWireMapper.data(PaymentWireMapper.data(wire))).isEqualTo(wire);
        var absent = wire.toBuilder().setDomestic(ua.obs.payment.api.v1.DomesticDetails.getDefaultInstance()).build();
        assertThat(PaymentWireMapper.data(absent).domestic().vatIncluded()).isNull();
        assertThat(PaymentWireMapper.data(PaymentWireMapper.data(absent))).isEqualTo(absent);
        assertThatThrownBy(() -> PaymentWireMapper.data(wire.toBuilder().setDomestic(wire.getDomestic().toBuilder().setCategoryValue(99)).build()))
                .isInstanceOf(PaymentProblem.class);
    }
    @Test void preservesDraftAbsenceAndExplicitZeroAcrossBothDirections() {
        var draft = PaymentData.newBuilder().setType(PaymentType.PAYMENT_TYPE_DOMESTIC).build();
        assertThat(PaymentWireMapper.data(draft).amountMinor()).isNull();
        assertThat(PaymentWireMapper.data(draft).regulatory()).isNull();
        assertThat(PaymentWireMapper.data(PaymentWireMapper.data(draft))).isEqualTo(draft);

        var zero = draft.toBuilder().setAmountMinor(0).setCurrency("").build();
        assertThat(PaymentWireMapper.data(zero).amountMinor()).isZero();
        assertThat(PaymentWireMapper.data(zero).currency()).isEmpty();
        assertThat(PaymentWireMapper.data(PaymentWireMapper.data(zero))).isEqualTo(zero);
    }

    @Test void preservesRegulatoryMetadataIncludingDatesDocumentReferencesAndVatAmounts() {
        UUID documentId = UUID.randomUUID();
        var regulatory = RegulatoryDetails.newBuilder()
                .setPurposeDetails(PurposeDetails.newBuilder().setDescription("Payment for IT services")
                        .setPrimaryDocumentNumber("INV-42").setPrimaryDocumentDate("2026-10-08")
                        .setVat(VatInfo.newBuilder().setTreatment("INCLUDED").setRatePercent(20).setAmountMinor(12345)))
                .setForeignTrade(ForeignTradeDetails.newBuilder().setContractNumber("CON-2")
                        .setContractDate("2026-09-01").setContractCurrency("USD")
                        .setInvoiceNumber("INV-42").setInvoiceDate("2026-10-08"))
                .addDocuments(SupportingDocument.newBuilder().setType("CONTRACT").setDocumentId(documentId.toString())
                        .setSha256("a".repeat(64))).build();
        var wire = PaymentData.newBuilder().setType(PaymentType.PAYMENT_TYPE_SWIFT).setRegulatory(regulatory).build();
        var domain = PaymentWireMapper.data(wire);
        assertThat(domain.regulatory().purposeDetails().primaryDocumentDate()).isEqualTo(LocalDate.of(2026, 10, 8));
        assertThat(domain.regulatory().purposeDetails().vat().amountMinor()).isEqualTo(12345L);
        assertThat(domain.regulatory().foreignTrade().contractDate()).isEqualTo(LocalDate.of(2026, 9, 1));
        assertThat(domain.regulatory().documents().getFirst().documentId()).isEqualTo(documentId);
        assertThat(PaymentWireMapper.data(domain)).isEqualTo(wire);
    }

    @Test void preservesNestedDraftAbsenceExplicitEmptyAndZeroRegulatoryValues() {
        var empty = PaymentData.newBuilder().setType(PaymentType.PAYMENT_TYPE_DOMESTIC)
                .setRegulatory(RegulatoryDetails.newBuilder()
                        .setPurposeDetails(PurposeDetails.newBuilder().setVat(VatInfo.getDefaultInstance()))
                        .setForeignTrade(ForeignTradeDetails.getDefaultInstance())
                        .addDocuments(SupportingDocument.getDefaultInstance())).build();
        var emptyDomain = PaymentWireMapper.data(empty);
        assertThat(emptyDomain.regulatory().purposeDetails().vat().ratePercent()).isNull();
        assertThat(emptyDomain.regulatory().purposeDetails().vat().amountMinor()).isNull();
        assertThat(emptyDomain.regulatory().documents().getFirst().documentId()).isNull();
        assertThat(PaymentWireMapper.data(emptyDomain)).isEqualTo(empty);

        var explicit = empty.toBuilder().setRegulatory(empty.getRegulatory().toBuilder()
                .setPurposeDetails(PurposeDetails.newBuilder().setDescription("").setPrimaryDocumentNumber("")
                        .setVat(VatInfo.newBuilder().setTreatment("").setRatePercent(0).setAmountMinor(0)))
                .setForeignTrade(ForeignTradeDetails.newBuilder().setContractNumber("").setContractCurrency("")
                        .setInvoiceNumber(""))
                .setDocuments(0, SupportingDocument.newBuilder().setType("").setSha256(""))).build();
        var explicitDomain = PaymentWireMapper.data(explicit);
        assertThat(explicitDomain.regulatory().purposeDetails().description()).isEmpty();
        assertThat(explicitDomain.regulatory().purposeDetails().vat().ratePercent()).isZero();
        assertThat(explicitDomain.regulatory().purposeDetails().vat().amountMinor()).isZero();
        assertThat(PaymentWireMapper.data(explicitDomain)).isEqualTo(explicit);
    }

    @Test void retainsNegativeVatValuesForDomainValidation() {
        var wire = PaymentData.newBuilder().setType(PaymentType.PAYMENT_TYPE_DOMESTIC)
                .setRegulatory(RegulatoryDetails.newBuilder().setPurposeDetails(PurposeDetails.newBuilder()
                        .setVat(VatInfo.newBuilder().setRatePercent(-20).setAmountMinor(-12345)))).build();
        var domain = PaymentWireMapper.data(wire);
        assertThat(domain.regulatory().purposeDetails().vat().ratePercent()).isEqualTo(-20);
        assertThat(domain.regulatory().purposeDetails().vat().amountMinor()).isEqualTo(-12345L);
        assertThat(PaymentWireMapper.data(domain)).isEqualTo(wire);
    }

    @Test void encodesRegulatoryAssessmentWarningsAndOptionalBooleanPresence() {
        var warning = new ua.obs.payment.domain.ValidationIssue("regulatory", "REFERENCE_DATA_STUB");
        var result = new ua.obs.payment.domain.ValidationResult(true, List.of(), 0L, null, List.of(warning),
                new ua.obs.payment.domain.RegulatoryAssessment("400000.00000001", true, false, true));
        var wire = PaymentWireMapper.validation(result);
        assertThat(wire.getValid()).isTrue();
        assertThat(wire.getIssuesList()).isEmpty();
        assertThat(wire.getWarningsCount()).isEqualTo(1);
        assertThat(wire.getWarnings(0).getField()).isEqualTo("regulatory");
        assertThat(wire.getWarnings(0).getCode()).isEqualTo("REFERENCE_DATA_STUB");
        assertThat(wire.hasAccountRevision()).isTrue();
        assertThat(wire.hasPolicyRevision()).isFalse();
        var assessment = wire.getRegulatoryAssessment();
        assertThat(assessment.getUahEquivalent()).isEqualTo("400000.00000001");
        assertThat(assessment.hasThresholdReached()).isTrue();
        assertThat(assessment.getThresholdReached()).isTrue();
        assertThat(assessment.hasCurrencySupervisionRequired()).isTrue();
        assertThat(assessment.getCurrencySupervisionRequired()).isFalse();
        assertThat(assessment.hasReferenceDataStub()).isTrue();
        assertThat(assessment.getReferenceDataStub()).isTrue();

        var unknown = PaymentWireMapper.validation(new ua.obs.payment.domain.ValidationResult(true, List.of(), null, null,
                List.of(), new ua.obs.payment.domain.RegulatoryAssessment(null, null, null, false))).getRegulatoryAssessment();
        assertThat(unknown.hasUahEquivalent()).isFalse();
        assertThat(unknown.hasThresholdReached()).isFalse();
        assertThat(unknown.hasCurrencySupervisionRequired()).isFalse();
        assertThat(unknown.hasReferenceDataStub()).isTrue();
        assertThat(unknown.getReferenceDataStub()).isFalse();
        assertThat(PaymentWireMapper.validation(new ua.obs.payment.domain.ValidationResult(true, List.of(), null, null))
                .hasRegulatoryAssessment()).isFalse();
    }

    @Test void preservesRichPaymentDataIncludingStructuredIdentificationAndTaxAmounts() {
        var address = new ua.obs.payment.domain.PartyAddress("UA", "Київська", "Київ", "Хрещатик", "1", "2", "01001");
        var party = new ua.obs.payment.domain.Party("UA903052990000026007233456789", "Отримувач", "12345678",
                "305299", "Банк", "UA", "Київ", "U", "EDRPOU", address);
        var tax = new ua.obs.payment.domain.TaxInfo("101", "Додаткова інформація", 12345L, "notice", "income", "UA123", "11010100");
        var correspondent = new ua.obs.payment.domain.Correspondent("CHASUS33", "Bank", "123", "US", "New York", "USABA", "123456789");
        var swift = new ua.obs.payment.domain.SwiftDetails("CHASUS33", "New York", "SHAR", UUID.randomUUID(), "TRF", List.of(correspondent));
        var data = new ua.obs.payment.domain.PaymentData(ua.obs.payment.domain.PaymentType.SWIFT, UUID.randomUUID(), null,
                "100", LocalDate.of(2026, 10, 8), LocalDate.of(2026, 10, 9), 9007199254740993L, "USD",
                "Payment for services", party, List.of(tax), party, party, swift);
        assertThat(PaymentWireMapper.data(PaymentWireMapper.data(data))).isEqualTo(data);
    }

    @Test void rejectsUnspecifiedAndUnknownEnumsMalformedIdsAndInvalidDates() {
        assertInvalid(() -> PaymentWireMapper.data(PaymentData.getDefaultInstance()));
        assertInvalid(() -> PaymentWireMapper.data(PaymentData.newBuilder().setTypeValue(123).build()));
        assertInvalid(() -> PaymentWireMapper.state(ua.obs.payment.api.v1.PaymentState.PAYMENT_STATE_UNSPECIFIED));
        assertInvalid(() -> PaymentWireMapper.state(ua.obs.payment.api.v1.PaymentState.UNRECOGNIZED));
        assertInvalid(() -> PaymentWireMapper.uuid("1-1-1-1-1"));
        assertInvalid(() -> PaymentWireMapper.data(PaymentData.newBuilder().setType(PaymentType.PAYMENT_TYPE_DOMESTIC)
                .setDocumentDate("2026-02-30").build()));
        assertInvalid(() -> PaymentWireMapper.data(PaymentData.newBuilder().setType(PaymentType.PAYMENT_TYPE_DOMESTIC)
                .setSourceAccountId("").build()));
        assertInvalid(() -> PaymentWireMapper.data(PaymentData.newBuilder().setType(PaymentType.PAYMENT_TYPE_SWIFT)
                .setRegulatory(RegulatoryDetails.newBuilder().setPurposeDetails(PurposeDetails.newBuilder()
                        .setPrimaryDocumentDate("2026-02-30"))).build()));
        assertInvalid(() -> PaymentWireMapper.data(PaymentData.newBuilder().setType(PaymentType.PAYMENT_TYPE_SWIFT)
                .setRegulatory(RegulatoryDetails.newBuilder().setForeignTrade(ForeignTradeDetails.newBuilder()
                        .setContractDate("2026-2-01"))).build()));
        assertInvalid(() -> PaymentWireMapper.data(PaymentData.newBuilder().setType(PaymentType.PAYMENT_TYPE_SWIFT)
                .setRegulatory(RegulatoryDetails.newBuilder().addDocuments(SupportingDocument.newBuilder()
                        .setDocumentId("1-1-1-1-1"))).build()));
    }

    @Test void retainsTimestampNanosecondsAndHistoryInitialStatePresence() {
        var at = Instant.parse("2026-10-08T13:01:02.123456789Z");
        var history = new ua.obs.payment.domain.PaymentHistory(UUID.randomUUID(), null, ua.obs.payment.domain.PaymentState.DRAFT,
                1, "CREATE", "rest/user/test", null, at);
        var wire = PaymentWireMapper.history(history);
        assertThat(wire.hasFromState()).isFalse();
        assertThat(wire.hasCode()).isFalse();
        assertThat(wire.getOccurredAt().getSeconds()).isEqualTo(at.getEpochSecond());
        assertThat(wire.getOccurredAt().getNanos()).isEqualTo(123456789);
    }

    private static void assertInvalid(Runnable action) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(PaymentProblem.class,
                problem -> { assertThat(problem.httpStatus()).isEqualTo(400); assertThat(problem.code()).isEqualTo("INVALID_REQUEST"); });
    }
}
