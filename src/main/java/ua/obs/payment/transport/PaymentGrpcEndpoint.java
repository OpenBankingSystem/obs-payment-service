package ua.obs.payment.transport;

import io.grpc.stub.StreamObserver;
import org.springframework.stereotype.Service;
import ua.obs.payment.api.v1.*;
import ua.obs.payment.application.PaymentOperations;
import ua.obs.payment.application.PaymentReads;
import ua.obs.payment.application.PayrollPaymentOperations;

@Service
public class PaymentGrpcEndpoint extends PaymentServiceGrpc.PaymentServiceImplBase {
    private final PaymentOperations operations;
    private final PaymentReads reads;
    private final PayrollPaymentOperations payroll;
    private final GrpcRequestContext context;
    private final GrpcResponseWriter responses;

    public PaymentGrpcEndpoint(PaymentOperations operations, PaymentReads reads,
            PayrollPaymentOperations payroll, GrpcRequestContext context, GrpcResponseWriter responses) {
        this.operations = operations;
        this.reads = reads;
        this.payroll = payroll;
        this.context = context;
        this.responses = responses;
    }

    @Override
    public void createPayrollDraft(CreatePayrollDraftRequest request, StreamObserver<Payment> observer) {
        responses.paymentMutation(observer, "PAYROLL_PAYMENT_CREATED", "CREATE", () -> {
            var command = PaymentWireMapper.payrollCommand(request);
            return PaymentWireMapper.payment(payroll.create(PaymentWireMapper.uuid(request.getClientId()), GrpcRequestContext.workload(),
                    request.getIdempotencyKey(), command));
        });
    }

    @Override
    public void readPayrollDraft(ReadPayrollDraftRequest request, StreamObserver<Payment> observer) {
        responses.payment(observer, () -> PaymentWireMapper.payment(payroll.read(PaymentWireMapper.uuid(request.getClientId()),
                PaymentWireMapper.uuid(request.getPaymentId()), GrpcRequestContext.workload())));
    }

    @Override
    public void createPayment(CreatePaymentRequest request, StreamObserver<Payment> observer) {
        responses.paymentMutation(observer, "PAYMENT_CREATED", "CREATE", () -> {
            var data = PaymentWireMapper.requestData(request);
            return PaymentWireMapper.payment(operations.create(context.actor(request.getCorporateContextToken()),
                    request.getIdempotencyKey(), PaymentWireMapper.data(data)));
        });
    }

    @Override
    public void createUahPayment(CreatePaymentRequest request, StreamObserver<Payment> observer) {
        responses.paymentMutation(observer, "PAYMENT_CREATED", "CREATE", () -> {
            var data = PaymentWireMapper.requestData(request);
            return PaymentWireMapper.payment(operations.createUah(context.actor(request.getCorporateContextToken()),
                    request.getIdempotencyKey(), PaymentWireMapper.data(data)));
        });
    }

    @Override
    public void replacePayment(ReplacePaymentRequest request, StreamObserver<Payment> observer) {
        responses.paymentMutation(observer, "PAYMENT_REPLACED", "UPDATE", () -> {
            var data = PaymentWireMapper.requestData(request);
            return PaymentWireMapper.payment(operations.replace(context.actor(request.getCorporateContextToken()),
                    request.getIdempotencyKey(), PaymentWireMapper.uuid(request.getPaymentId()),
                    PaymentWireMapper.revision(request.hasExpectedRevision(), request.getExpectedRevision()), PaymentWireMapper.data(data)));
        });
    }

    @Override
    public void readPayment(ReadPaymentRequest request, StreamObserver<Payment> observer) {
        responses.payment(observer, () -> PaymentWireMapper.payment(reads.get(context.actor(request.getCorporateContextToken()),
                PaymentWireMapper.uuid(request.getPaymentId()))));
    }

    @Override
    public void listPayments(ListPaymentsRequest request, StreamObserver<PaymentPage> observer) {
        responses.payment(observer, () -> PaymentWireMapper.page(reads.list(context.actor(request.getCorporateContextToken()),
                request.hasState() ? PaymentWireMapper.state(request.getState()) : null,
                request.getPage(), request.hasSize() ? request.getSize() : 50)));
    }

    @Override
    public void validatePayment(ValidatePaymentRequest request, StreamObserver<ValidationResult> observer) {
        responses.payment(observer, () -> PaymentWireMapper.validation(reads.validate(context.actor(request.getCorporateContextToken()),
                PaymentWireMapper.uuid(request.getPaymentId()), PaymentWireMapper.revision(request.hasExpectedRevision(), request.getExpectedRevision()))));
    }

    @Override
    public void markReady(PaymentMutationRequest request, StreamObserver<Payment> observer) {
        responses.paymentMutation(observer, "PAYMENT_READY", "UPDATE", () -> PaymentWireMapper.payment(operations.ready(context.actor(request.getCorporateContextToken()),
                request.getIdempotencyKey(), PaymentWireMapper.uuid(request.getPaymentId()),
                PaymentWireMapper.revision(request.hasExpectedRevision(), request.getExpectedRevision()))));
    }

    @Override
    public void submitPayment(PaymentMutationRequest request, StreamObserver<Payment> observer) {
        responses.paymentMutation(observer, "PAYMENT_SUBMITTED", "SUBMIT", () -> PaymentWireMapper.payment(operations.submit(context.actor(request.getCorporateContextToken()),
                request.getIdempotencyKey(), PaymentWireMapper.uuid(request.getPaymentId()),
                PaymentWireMapper.revision(request.hasExpectedRevision(), request.getExpectedRevision()))));
    }

    @Override
    public void cancelPayment(PaymentMutationRequest request, StreamObserver<Payment> observer) {
        responses.paymentMutation(observer, "PAYMENT_CANCELLED", "CANCEL", () -> PaymentWireMapper.payment(operations.cancel(context.actor(request.getCorporateContextToken()),
                request.getIdempotencyKey(), PaymentWireMapper.uuid(request.getPaymentId()),
                PaymentWireMapper.revision(request.hasExpectedRevision(), request.getExpectedRevision()))));
    }

    @Override
    public void retryPayment(PaymentMutationRequest request, StreamObserver<Payment> observer) {
        responses.paymentMutation(observer, "PAYMENT_RETRIED", "SUBMIT", () -> PaymentWireMapper.payment(operations.retry(context.actor(request.getCorporateContextToken()),
                request.getIdempotencyKey(), PaymentWireMapper.uuid(request.getPaymentId()),
                PaymentWireMapper.revision(request.hasExpectedRevision(), request.getExpectedRevision()))));
    }

    @Override
    public void listHistory(ListHistoryRequest request, StreamObserver<PaymentHistoryPage> observer) {
        responses.payment(observer, () -> {
            int size = request.hasSize() ? request.getSize() : 50;
            var events = reads.history(context.actor(request.getCorporateContextToken()), PaymentWireMapper.uuid(request.getPaymentId()),
                    request.getPage(), size);
            return PaymentWireMapper.historyPage(events, request.getPage(), size);
        });
    }

    @Override
    public void authorizePayment(AuthorizePaymentRequest request, StreamObserver<Payment> observer) {
        responses.paymentMutation(observer, "PAYMENT_AUTHORIZED", "SIGN", () -> PaymentWireMapper.payment(operations.authorize(PaymentWireMapper.uuid(request.getClientId()),
                PaymentWireMapper.uuid(request.getPaymentId()), PaymentWireMapper.revision(request.hasExpectedRevision(), request.getExpectedRevision()),
                request.getContentHash(), request.getAuthorizationReference(), request.getIdempotencyKey(), GrpcRequestContext.workload())));
    }

    @Override
    public void updateBankStatus(UpdateBankStatusRequest request, StreamObserver<Payment> observer) {
        responses.paymentMutation(observer, "PAYMENT_BANK_STATUS_CHANGED", "UPDATE", () -> PaymentWireMapper.payment(operations.bankStatus(PaymentWireMapper.uuid(request.getClientId()),
                PaymentWireMapper.uuid(request.getPaymentId()), request.getBankPaymentId(), PaymentWireMapper.state(request.getState()),
                request.getEventId(), GrpcRequestContext.workload(), request.hasContentHash() ? request.getContentHash() : null)));
    }
}
