package ua.obs.payment.transport;

import ua.obs.payment.api.v1.BudgetPayment;
import ua.obs.payment.application.BudgetPayments;

final class BudgetPaymentWireMapper {
    private BudgetPaymentWireMapper() { }

    static ua.obs.payment.api.v1.BudgetPayments payments(BudgetPayments.Result result) {
        return ua.obs.payment.api.v1.BudgetPayments.newBuilder().setTruncated(result.truncated()).addAllPayments(result.payments().stream().map(BudgetPaymentWireMapper::payment).toList()).build();
    }
    private static BudgetPayment payment(BudgetPayments.Item item) {
        var data = item.data(); var party = data.beneficiary();
        var payment = BudgetPayment.newBuilder().setPaymentId(item.id().toString()).setState(PaymentWireMapper.state(item.state())).setCurrency(text(data.currency())).setPurpose(text(data.purpose()));
        if (data.valueDate() != null) payment.setValueDate(data.valueDate().toString());
        if (data.amountMinor() != null) payment.setAmountMinor(data.amountMinor());
        if (party != null) payment.setCounterpartyIban(text(party.account())).setCounterpartyTaxId(text(party.taxId())).setCounterpartyName(text(party.name()));
        return payment.build();
    }
    private static String text(String value) { return value == null ? "" : value; }
}
