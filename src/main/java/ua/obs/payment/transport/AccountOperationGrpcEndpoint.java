package ua.obs.payment.transport;

import io.grpc.stub.StreamObserver;
import org.springframework.stereotype.Service;
import ua.obs.payment.api.v1.*;
import ua.obs.payment.application.AccountOperationReads;
import ua.obs.payment.application.BankAccountOperations;

@Service
public class AccountOperationGrpcEndpoint extends PaymentAccountOperationsServiceGrpc.PaymentAccountOperationsServiceImplBase {
    private final AccountOperationReads reads;
    private final BankAccountOperations bank;
    private final GrpcRequestContext context;
    private final GrpcResponseWriter responses;

    public AccountOperationGrpcEndpoint(AccountOperationReads reads, BankAccountOperations bank,
            GrpcRequestContext context, GrpcResponseWriter responses) {
        this.reads = reads;
        this.bank = bank;
        this.context = context;
        this.responses = responses;
    }

    @Override public void listAccountOperations(ListAccountOperationsRequest request, StreamObserver<AccountOperationPage> observer) {
        responses.accountOperation(observer, () -> AccountOperationWireMapper.page(reads.list(context.actor(request.getCorporateContextToken()),
                PaymentWireMapper.uuid(request.getAccountId()), AccountOperationWireMapper.filter(request.hasDirection(),
                        request.getDirection(), request.hasFrom() ? request.getFrom() : null, request.hasTo() ? request.getTo() : null),
                request.getPage(), request.hasSize() ? request.getSize() : 50)));
    }

    @Override public void summarizeAccountOperations(SummarizeAccountOperationsRequest request,
            StreamObserver<AccountOperationSummary> observer) {
        responses.accountOperation(observer, () -> AccountOperationWireMapper.summary(reads.summary(context.actor(request.getCorporateContextToken()),
                PaymentWireMapper.uuid(request.getAccountId()), AccountOperationWireMapper.filter(request.hasDirection(),
                        request.getDirection(), request.hasFrom() ? request.getFrom() : null, request.hasTo() ? request.getTo() : null))));
    }

    @Override public void recordAccountOperation(RecordAccountOperationRequest request, StreamObserver<AccountOperation> observer) {
        responses.accountOperationMutation(observer, "ACCOUNT_OPERATION_RECORDED", "CREATE", () -> AccountOperationWireMapper.operation(bank.record(AccountOperationWireMapper.command(request), GrpcRequestContext.workload())));
    }
}
