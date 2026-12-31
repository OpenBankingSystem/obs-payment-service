package ua.obs.payment.transport;

import com.google.protobuf.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.UUID;
import java.util.function.Consumer;
import ua.obs.payment.api.v1.*;
import ua.obs.payment.domain.PaymentProblem;
import ua.obs.payment.domain.PaymentSnapshot;

/** Shared typed payment contract; protobuf presence is preserved for unfinished drafts. */
public final class PaymentWireMapper {
    private PaymentWireMapper() {}

    public static Payment payment(PaymentSnapshot value) {
        var result = Payment.newBuilder().setId(value.id().toString()).setClientId(value.clientId().toString())
                .setCreatedBy(value.createdBy().toString()).setData(data(value.data())).setState(state(value.state()))
                .setRevision(value.revision()).setContentHash(value.contentHash())
                .setCreatedAt(timestamp(value.createdAt())).setUpdatedAt(timestamp(value.updatedAt()));
        set(value.authorizationReference(), result::setAuthorizationReference);
        set(value.bankPaymentId(), result::setBankPaymentId);
        set(value.failureCode(), result::setFailureCode);
        return result.build();
    }

    public static PaymentData requestData(CreatePaymentRequest request) {
        if (!request.hasData()) throw invalid();
        return request.getData();
    }

    public static PaymentData requestData(ReplacePaymentRequest request) {
        if (!request.hasData()) throw invalid();
        return request.getData();
    }

    public static ua.obs.payment.domain.PayrollDraftCommand payrollCommand(CreatePayrollDraftRequest request) {
        if (!request.hasData() || request.getKind() == PayrollPaymentKind.PAYROLL_PAYMENT_KIND_UNSPECIFIED
                || request.getKind() == PayrollPaymentKind.UNRECOGNIZED) throw invalid();
        return new ua.obs.payment.domain.PayrollDraftCommand(uuid(request.getSourceProjectId()),
                uuid(request.getSourceRunId()), uuid(request.getSourceLineId()),
                ua.obs.payment.domain.PayrollPaymentKind.valueOf(request.getKind().name().substring("PAYROLL_PAYMENT_KIND_".length())),
                data(request.getData()));
    }

    public static long revision(boolean present, long value) {
        if (!present || value < 1) throw invalid();
        return value;
    }

    public static PaymentHistoryPage historyPage(java.util.List<ua.obs.payment.domain.PaymentHistory> events, int page, int size) {
        return PaymentHistoryPage.newBuilder().addAllEvents(events.stream().map(PaymentWireMapper::history).toList())
                .setPage(page).setSize(size).build();
    }

    public static ua.obs.payment.domain.PaymentData data(PaymentData value) {
        return new ua.obs.payment.domain.PaymentData(type(value.getType()),
                value.hasSourceAccountId() ? uuid(value.getSourceAccountId()) : null,
                value.hasDestinationAccountId() ? uuid(value.getDestinationAccountId()) : null,
                value.hasDocumentNumber() ? value.getDocumentNumber() : null,
                value.hasDocumentDate() ? date(value.getDocumentDate()) : null,
                value.hasValueDate() ? date(value.getValueDate()) : null,
                value.hasAmountMinor() ? value.getAmountMinor() : null,
                value.hasCurrency() ? value.getCurrency() : null,
                value.hasPurpose() ? value.getPurpose() : null,
                value.hasBeneficiary() ? party(value.getBeneficiary()) : null,
                value.getTaxesList().stream().map(PaymentWireMapper::tax).toList(),
                value.hasActualPayer() ? party(value.getActualPayer()) : null,
                value.hasActualBeneficiary() ? party(value.getActualBeneficiary()) : null,
                value.hasSwift() ? swift(value.getSwift()) : null,
                value.hasRegulatory() ? regulatory(value.getRegulatory()) : null,
                value.hasDomestic() ? domestic(value.getDomestic()) : null);
    }

    public static PaymentData data(ua.obs.payment.domain.PaymentData value) {
        var result = PaymentData.newBuilder().setType(type(value.type()));
        set(value.sourceAccountId(), result::setSourceAccountId);
        set(value.destinationAccountId(), result::setDestinationAccountId);
        set(value.documentNumber(), result::setDocumentNumber);
        if (value.documentDate() != null) result.setDocumentDate(value.documentDate().toString());
        if (value.valueDate() != null) result.setValueDate(value.valueDate().toString());
        if (value.amountMinor() != null) result.setAmountMinor(value.amountMinor());
        set(value.currency(), result::setCurrency);
        set(value.purpose(), result::setPurpose);
        if (value.beneficiary() != null) result.setBeneficiary(party(value.beneficiary()));
        result.addAllTaxes(value.taxes().stream().map(PaymentWireMapper::tax).toList());
        if (value.actualPayer() != null) result.setActualPayer(party(value.actualPayer()));
        if (value.actualBeneficiary() != null) result.setActualBeneficiary(party(value.actualBeneficiary()));
        if (value.swift() != null) result.setSwift(swift(value.swift()));
        if (value.regulatory() != null) result.setRegulatory(regulatory(value.regulatory()));
        if (value.domestic() != null) result.setDomestic(domestic(value.domestic()));
        return result.build();
    }

    private static ua.obs.payment.domain.DomesticDetails domestic(DomesticDetails value) {
        ua.obs.payment.domain.PaymentCategory category = null;
        if (value.hasCategory()) {
            category = switch (value.getCategory()) {
                case PAYMENT_CATEGORY_COUNTERPARTY -> ua.obs.payment.domain.PaymentCategory.COUNTERPARTY;
                case PAYMENT_CATEGORY_BUDGET -> ua.obs.payment.domain.PaymentCategory.BUDGET;
                case PAYMENT_CATEGORY_OWN_ACCOUNTS -> ua.obs.payment.domain.PaymentCategory.OWN_ACCOUNTS;
                case PAYMENT_CATEGORY_UNSPECIFIED, UNRECOGNIZED -> throw invalid();
            };
        }
        ua.obs.payment.domain.TransferPriority priority = null;
        if (value.hasTransferPriority()) {
            priority = switch (value.getTransferPriority()) {
                case TRANSFER_PRIORITY_STANDARD -> ua.obs.payment.domain.TransferPriority.STANDARD;
                case TRANSFER_PRIORITY_URGENT -> ua.obs.payment.domain.TransferPriority.URGENT;
                case TRANSFER_PRIORITY_UNSPECIFIED, UNRECOGNIZED -> throw invalid();
            };
        }
        return new ua.obs.payment.domain.DomesticDetails(category, priority,
                value.hasCurrencyCode() ? value.getCurrencyCode() : null,
                value.hasVatIncluded() ? value.getVatIncluded() : null,
                value.hasVatRatePercent() ? value.getVatRatePercent() : null,
                value.hasVatAmountMinor() ? value.getVatAmountMinor() : null);
    }

    private static DomesticDetails domestic(ua.obs.payment.domain.DomesticDetails value) {
        var result = DomesticDetails.newBuilder();
        if (value.category() != null) result.setCategory(PaymentCategory.valueOf("PAYMENT_CATEGORY_" + value.category().name()));
        if (value.transferPriority() != null) result.setTransferPriority(TransferPriority.valueOf("TRANSFER_PRIORITY_" + value.transferPriority().name()));
        set(value.currencyCode(), result::setCurrencyCode);
        if (value.vatIncluded() != null) result.setVatIncluded(value.vatIncluded());
        if (value.vatRatePercent() != null) result.setVatRatePercent(value.vatRatePercent());
        if (value.vatAmountMinor() != null) result.setVatAmountMinor(value.vatAmountMinor());
        return result.build();
    }

    public static PaymentPage page(ua.obs.payment.domain.PaymentPage value) {
        return PaymentPage.newBuilder().addAllPayments(value.payments().stream().map(PaymentWireMapper::payment).toList())
                .setPage(value.page()).setSize(value.size()).setHasNext(value.hasNext()).build();
    }

    public static ValidationResult validation(ua.obs.payment.domain.ValidationResult value) {
        var result = ValidationResult.newBuilder().setValid(value.valid()).addAllIssues(value.issues().stream()
                .map(issue -> ValidationIssue.newBuilder().setField(issue.field()).setCode(issue.code()).build()).toList());
        if (value.accountRevision() != null) result.setAccountRevision(value.accountRevision());
        if (value.policyRevision() != null) result.setPolicyRevision(value.policyRevision());
        result.addAllWarnings(value.warnings().stream()
                .map(issue -> ValidationIssue.newBuilder().setField(issue.field()).setCode(issue.code()).build()).toList());
        if (value.regulatoryAssessment() != null) result.setRegulatoryAssessment(assessment(value.regulatoryAssessment()));
        return result.build();
    }

    public static PaymentHistory history(ua.obs.payment.domain.PaymentHistory value) {
        var result = PaymentHistory.newBuilder().setId(value.id().toString()).setToState(state(value.toState()))
                .setRevision(value.revision()).setOperation(value.operation()).setCaller(value.caller())
                .setOccurredAt(timestamp(value.occurredAt()));
        if (value.fromState() != null) result.setFromState(state(value.fromState()));
        set(value.code(), result::setCode);
        return result.build();
    }

    public static UUID uuid(String value) {
        try {
            UUID parsed = UUID.fromString(value);
            if (!parsed.toString().equalsIgnoreCase(value)) throw invalid();
            return parsed;
        } catch (IllegalArgumentException | NullPointerException exception) {
            throw invalid();
        }
    }

    public static ua.obs.payment.domain.PaymentState state(PaymentState value) {
        return switch (value) {
            case PAYMENT_STATE_DRAFT -> ua.obs.payment.domain.PaymentState.DRAFT;
            case PAYMENT_STATE_READY -> ua.obs.payment.domain.PaymentState.READY;
            case PAYMENT_STATE_AUTHORIZED -> ua.obs.payment.domain.PaymentState.AUTHORIZED;
            case PAYMENT_STATE_QUEUED -> ua.obs.payment.domain.PaymentState.QUEUED;
            case PAYMENT_STATE_SENDING -> ua.obs.payment.domain.PaymentState.SENDING;
            case PAYMENT_STATE_IN_BANK -> ua.obs.payment.domain.PaymentState.IN_BANK;
            case PAYMENT_STATE_EXECUTED -> ua.obs.payment.domain.PaymentState.EXECUTED;
            case PAYMENT_STATE_REJECTED -> ua.obs.payment.domain.PaymentState.REJECTED;
            case PAYMENT_STATE_FAILED -> ua.obs.payment.domain.PaymentState.FAILED;
            case PAYMENT_STATE_CANCELLED -> ua.obs.payment.domain.PaymentState.CANCELLED;
            case PAYMENT_STATE_UNDER_REVIEW -> ua.obs.payment.domain.PaymentState.UNDER_REVIEW;
            case PAYMENT_STATE_OUTCOME_UNKNOWN -> ua.obs.payment.domain.PaymentState.OUTCOME_UNKNOWN;
            case PAYMENT_STATE_UNSPECIFIED, UNRECOGNIZED -> throw invalid();
        };
    }

    public static PaymentState state(ua.obs.payment.domain.PaymentState value) {
        return PaymentState.valueOf("PAYMENT_STATE_" + value.name());
    }

    public static ua.obs.payment.domain.PaymentType type(PaymentType value) {
        return switch (value) {
            case PAYMENT_TYPE_DOMESTIC -> ua.obs.payment.domain.PaymentType.DOMESTIC;
            case PAYMENT_TYPE_INSTANT -> ua.obs.payment.domain.PaymentType.INSTANT;
            case PAYMENT_TYPE_INTERNAL -> ua.obs.payment.domain.PaymentType.INTERNAL;
            case PAYMENT_TYPE_DOMESTIC_FX -> ua.obs.payment.domain.PaymentType.DOMESTIC_FX;
            case PAYMENT_TYPE_SWIFT -> ua.obs.payment.domain.PaymentType.SWIFT;
            case PAYMENT_TYPE_UNSPECIFIED, UNRECOGNIZED -> throw invalid();
        };
    }

    private static PaymentType type(ua.obs.payment.domain.PaymentType value) {
        return PaymentType.valueOf("PAYMENT_TYPE_" + value.name());
    }

    private static ua.obs.payment.domain.Party party(Party value) {
        return new ua.obs.payment.domain.Party(value.hasAccount() ? value.getAccount() : null,
                value.hasName() ? value.getName() : null, value.hasTaxId() ? value.getTaxId() : null,
                value.hasBankCode() ? value.getBankCode() : null, value.hasBankName() ? value.getBankName() : null,
                value.hasCountry() ? value.getCountry() : null, value.hasAddress() ? value.getAddress() : null,
                value.hasType() ? value.getType() : null,
                value.hasIdentificationScheme() ? value.getIdentificationScheme() : null,
                value.hasStructuredAddress() ? address(value.getStructuredAddress()) : null);
    }

    private static Party party(ua.obs.payment.domain.Party value) {
        var result = Party.newBuilder();
        set(value.account(), result::setAccount); set(value.name(), result::setName);
        set(value.taxId(), result::setTaxId); set(value.bankCode(), result::setBankCode);
        set(value.bankName(), result::setBankName); set(value.country(), result::setCountry);
        set(value.address(), result::setAddress); set(value.type(), result::setType);
        set(value.identificationScheme(), result::setIdentificationScheme);
        if (value.structuredAddress() != null) result.setStructuredAddress(address(value.structuredAddress()));
        return result.build();
    }

    private static ua.obs.payment.domain.PartyAddress address(PartyAddress value) {
        return new ua.obs.payment.domain.PartyAddress(value.hasCountry() ? value.getCountry() : null,
                value.hasRegion() ? value.getRegion() : null, value.hasCity() ? value.getCity() : null,
                value.hasStreet() ? value.getStreet() : null, value.hasBuilding() ? value.getBuilding() : null,
                value.hasRoom() ? value.getRoom() : null, value.hasPostalCode() ? value.getPostalCode() : null);
    }

    private static PartyAddress address(ua.obs.payment.domain.PartyAddress value) {
        var result = PartyAddress.newBuilder();
        set(value.country(), result::setCountry); set(value.region(), result::setRegion); set(value.city(), result::setCity);
        set(value.street(), result::setStreet); set(value.building(), result::setBuilding);
        set(value.room(), result::setRoom); set(value.postalCode(), result::setPostalCode);
        return result.build();
    }

    private static ua.obs.payment.domain.TaxInfo tax(TaxInfo value) {
        return new ua.obs.payment.domain.TaxInfo(value.hasCode() ? value.getCode() : null,
                value.hasAdditionalInfo() ? value.getAdditionalInfo() : null,
                value.hasAmountMinor() ? value.getAmountMinor() : null, value.hasNotification() ? value.getNotification() : null,
                value.hasTaxType() ? value.getTaxType() : null, value.hasAccount() ? value.getAccount() : null,
                value.hasBudgetCode() ? value.getBudgetCode() : null);
    }

    private static TaxInfo tax(ua.obs.payment.domain.TaxInfo value) {
        var result = TaxInfo.newBuilder();
        set(value.code(), result::setCode); set(value.additionalInfo(), result::setAdditionalInfo);
        if (value.amountMinor() != null) result.setAmountMinor(value.amountMinor());
        set(value.notification(), result::setNotification); set(value.taxType(), result::setTaxType);
        set(value.account(), result::setAccount); set(value.budgetCode(), result::setBudgetCode);
        return result.build();
    }

    private static ua.obs.payment.domain.SwiftDetails swift(SwiftDetails value) {
        return new ua.obs.payment.domain.SwiftDetails(value.hasBeneficiaryBic() ? value.getBeneficiaryBic() : null,
                value.hasBeneficiaryBankAddress() ? value.getBeneficiaryBankAddress() : null,
                value.hasChargeBearer() ? value.getChargeBearer() : null,
                value.hasFeeAccountId() ? uuid(value.getFeeAccountId()) : null,
                value.hasOperationCode() ? value.getOperationCode() : null,
                value.getCorrespondentsList().stream().map(PaymentWireMapper::correspondent).toList());
    }

    private static SwiftDetails swift(ua.obs.payment.domain.SwiftDetails value) {
        var result = SwiftDetails.newBuilder();
        set(value.beneficiaryBic(), result::setBeneficiaryBic);
        set(value.beneficiaryBankAddress(), result::setBeneficiaryBankAddress);
        set(value.chargeBearer(), result::setChargeBearer); set(value.feeAccountId(), result::setFeeAccountId);
        set(value.operationCode(), result::setOperationCode);
        result.addAllCorrespondents(value.correspondents().stream().map(PaymentWireMapper::correspondent).toList());
        return result.build();
    }

    private static ua.obs.payment.domain.Correspondent correspondent(Correspondent value) {
        return new ua.obs.payment.domain.Correspondent(value.hasBic() ? value.getBic() : null,
                value.hasBankName() ? value.getBankName() : null, value.hasAccount() ? value.getAccount() : null,
                value.hasCountry() ? value.getCountry() : null, value.hasAddress() ? value.getAddress() : null,
                value.hasClearingSystemCode() ? value.getClearingSystemCode() : null,
                value.hasClearingBankId() ? value.getClearingBankId() : null);
    }

    private static Correspondent correspondent(ua.obs.payment.domain.Correspondent value) {
        var result = Correspondent.newBuilder();
        set(value.bic(), result::setBic); set(value.bankName(), result::setBankName); set(value.account(), result::setAccount);
        set(value.country(), result::setCountry); set(value.address(), result::setAddress);
        set(value.clearingSystemCode(), result::setClearingSystemCode); set(value.clearingBankId(), result::setClearingBankId);
        return result.build();
    }

    private static ua.obs.payment.domain.RegulatoryDetails regulatory(RegulatoryDetails value) {
        return new ua.obs.payment.domain.RegulatoryDetails(
                value.hasPurposeDetails() ? purpose(value.getPurposeDetails()) : null,
                value.hasForeignTrade() ? foreignTrade(value.getForeignTrade()) : null,
                value.getDocumentsList().stream().map(PaymentWireMapper::document).toList());
    }

    private static RegulatoryDetails regulatory(ua.obs.payment.domain.RegulatoryDetails value) {
        var result = RegulatoryDetails.newBuilder();
        if (value.purposeDetails() != null) result.setPurposeDetails(purpose(value.purposeDetails()));
        if (value.foreignTrade() != null) result.setForeignTrade(foreignTrade(value.foreignTrade()));
        result.addAllDocuments(value.documents().stream().map(PaymentWireMapper::document).toList());
        return result.build();
    }

    private static ua.obs.payment.domain.PurposeDetails purpose(PurposeDetails value) {
        return new ua.obs.payment.domain.PurposeDetails(value.hasDescription() ? value.getDescription() : null,
                value.hasPrimaryDocumentNumber() ? value.getPrimaryDocumentNumber() : null,
                value.hasPrimaryDocumentDate() ? date(value.getPrimaryDocumentDate()) : null,
                value.hasVat() ? vat(value.getVat()) : null);
    }

    private static PurposeDetails purpose(ua.obs.payment.domain.PurposeDetails value) {
        var result = PurposeDetails.newBuilder();
        set(value.description(), result::setDescription);
        set(value.primaryDocumentNumber(), result::setPrimaryDocumentNumber);
        if (value.primaryDocumentDate() != null) result.setPrimaryDocumentDate(value.primaryDocumentDate().toString());
        if (value.vat() != null) result.setVat(vat(value.vat()));
        return result.build();
    }

    private static ua.obs.payment.domain.VatInfo vat(VatInfo value) {
        return new ua.obs.payment.domain.VatInfo(value.hasTreatment() ? value.getTreatment() : null,
                value.hasRatePercent() ? value.getRatePercent() : null,
                value.hasAmountMinor() ? value.getAmountMinor() : null);
    }

    private static VatInfo vat(ua.obs.payment.domain.VatInfo value) {
        var result = VatInfo.newBuilder();
        set(value.treatment(), result::setTreatment);
        if (value.ratePercent() != null) result.setRatePercent(value.ratePercent());
        if (value.amountMinor() != null) result.setAmountMinor(value.amountMinor());
        return result.build();
    }

    private static ua.obs.payment.domain.ForeignTradeDetails foreignTrade(ForeignTradeDetails value) {
        return new ua.obs.payment.domain.ForeignTradeDetails(value.hasContractNumber() ? value.getContractNumber() : null,
                value.hasContractDate() ? date(value.getContractDate()) : null,
                value.hasContractCurrency() ? value.getContractCurrency() : null,
                value.hasInvoiceNumber() ? value.getInvoiceNumber() : null,
                value.hasInvoiceDate() ? date(value.getInvoiceDate()) : null);
    }

    private static ForeignTradeDetails foreignTrade(ua.obs.payment.domain.ForeignTradeDetails value) {
        var result = ForeignTradeDetails.newBuilder();
        set(value.contractNumber(), result::setContractNumber);
        if (value.contractDate() != null) result.setContractDate(value.contractDate().toString());
        set(value.contractCurrency(), result::setContractCurrency);
        set(value.invoiceNumber(), result::setInvoiceNumber);
        if (value.invoiceDate() != null) result.setInvoiceDate(value.invoiceDate().toString());
        return result.build();
    }

    private static ua.obs.payment.domain.SupportingDocument document(SupportingDocument value) {
        return new ua.obs.payment.domain.SupportingDocument(value.hasType() ? value.getType() : null,
                value.hasDocumentId() ? uuid(value.getDocumentId()) : null,
                value.hasSha256() ? value.getSha256() : null);
    }

    private static SupportingDocument document(ua.obs.payment.domain.SupportingDocument value) {
        var result = SupportingDocument.newBuilder();
        set(value.type(), result::setType);
        set(value.documentId(), result::setDocumentId);
        set(value.sha256(), result::setSha256);
        return result.build();
    }

    private static RegulatoryAssessment assessment(ua.obs.payment.domain.RegulatoryAssessment value) {
        var result = RegulatoryAssessment.newBuilder().setReferenceDataStub(value.referenceDataStub());
        set(value.uahEquivalent(), result::setUahEquivalent);
        if (value.thresholdReached() != null) result.setThresholdReached(value.thresholdReached());
        if (value.currencySupervisionRequired() != null) result.setCurrencySupervisionRequired(value.currencySupervisionRequired());
        return result.build();
    }

    private static LocalDate date(String value) {
        try {
            LocalDate parsed = LocalDate.parse(value);
            if (!parsed.toString().equals(value)) throw invalid();
            return parsed;
        } catch (DateTimeParseException exception) { throw invalid(); }
    }

    private static Timestamp timestamp(Instant value) {
        return Timestamp.newBuilder().setSeconds(value.getEpochSecond()).setNanos(value.getNano()).build();
    }
    private static void set(String value, Consumer<String> setter) { if (value != null) setter.accept(value); }
    private static void set(UUID value, Consumer<String> setter) { if (value != null) setter.accept(value.toString()); }
    private static PaymentProblem invalid() { return new PaymentProblem(400, "INVALID_REQUEST"); }
}
