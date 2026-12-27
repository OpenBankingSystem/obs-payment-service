package ua.obs.payment.transport;

import io.grpc.stub.StreamObserver;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import ua.obs.payment.api.v1.*;
import ua.obs.payment.application.BudgetPayments;

@Service
public class BudgetPaymentsGrpcEndpoint extends PaymentBudgetServiceGrpc.PaymentBudgetServiceImplBase {
    private final BudgetPayments payments;
    private final GrpcResponseWriter responses;
    public BudgetPaymentsGrpcEndpoint(BudgetPayments payments, GrpcResponseWriter responses) { this.payments = payments; this.responses = responses; }

    @Override public void listBudgetPayments(ListBudgetPaymentsRequest request, StreamObserver<ua.obs.payment.api.v1.BudgetPayments> observer) {
        responses.payment(observer, () -> BudgetPaymentWireMapper.payments(payments.list(PaymentWireMapper.uuid(request.getClientId()),
                request.getPaymentIdsList().stream().map(PaymentWireMapper::uuid).collect(Collectors.toSet()))));
    }
}
