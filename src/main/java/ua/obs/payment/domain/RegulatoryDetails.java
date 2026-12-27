package ua.obs.payment.domain;

public record RegulatoryDetails(PurposeDetails purposeDetails, ForeignTradeDetails foreignTrade, java.util.List<SupportingDocument> documents) {
    public RegulatoryDetails { documents = documents == null ? java.util.List.of() : java.util.List.copyOf(documents); }
}
