package ua.obs.payment.transport;

import io.grpc.stub.StreamObserver;
import org.springframework.stereotype.Service;
import ua.obs.payment.api.v1.*;
import ua.obs.payment.application.BackofficePaymentReads;

@Service
public class PaymentBackofficeGrpcEndpoint extends PaymentBackofficeServiceGrpc.PaymentBackofficeServiceImplBase {
    private final BackofficePaymentReads reads;
    private final GrpcResponseWriter responses;

    public PaymentBackofficeGrpcEndpoint(BackofficePaymentReads reads, GrpcResponseWriter responses) {
        this.reads = reads;
        this.responses = responses;
    }

    @Override
    public void listPayments(BackofficeListPaymentsRequest request, StreamObserver<PaymentPage> observer) {
        responses.backoffice(observer, () -> PaymentWireMapper.page(reads.list(
                BackofficePaymentWireMapper.identifier(request.getEmployeeId()), GrpcRequestContext.workload(),
                BackofficePaymentWireMapper.filter(request), request.getPage(), request.hasSize() ? request.getSize() : 50)));
    }

    @Override
    public void readPayment(BackofficeReadPaymentRequest request, StreamObserver<Payment> observer) {
        responses.backoffice(observer, () -> PaymentWireMapper.payment(reads.read(
                BackofficePaymentWireMapper.identifier(request.getEmployeeId()), GrpcRequestContext.workload(),
                BackofficePaymentWireMapper.identifier(request.getPaymentId()),
                request.hasClientId() ? BackofficePaymentWireMapper.identifier(request.getClientId()) : null)));
    }

    @Override
    public void listHistory(BackofficeListHistoryRequest request, StreamObserver<BackofficePaymentHistoryPage> observer) {
        responses.backoffice(observer, () -> BackofficePaymentWireMapper.history(reads.history(
                BackofficePaymentWireMapper.identifier(request.getEmployeeId()), GrpcRequestContext.workload(),
                BackofficePaymentWireMapper.identifier(request.getPaymentId()),
                request.hasClientId() ? BackofficePaymentWireMapper.identifier(request.getClientId()) : null,
                request.getPage(), request.hasSize() ? request.getSize() : 50)));
    }
}
