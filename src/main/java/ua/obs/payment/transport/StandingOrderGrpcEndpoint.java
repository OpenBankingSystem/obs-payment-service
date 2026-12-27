package ua.obs.payment.transport;

import io.grpc.stub.StreamObserver;
import org.springframework.stereotype.Service;
import ua.obs.payment.api.v1.*;
import ua.obs.payment.application.StandingOrders;

@Service
public class StandingOrderGrpcEndpoint extends PaymentStandingOrderServiceGrpc.PaymentStandingOrderServiceImplBase {
    private final StandingOrders orders;
    private final GrpcRequestContext context;
    private final GrpcResponseWriter responses;
    public StandingOrderGrpcEndpoint(StandingOrders orders, GrpcRequestContext context, GrpcResponseWriter responses) { this.orders = orders; this.context = context; this.responses = responses; }

    @Override public void readStandingOrder(ReadStandingOrderRequest request, StreamObserver<StandingOrder> observer) {
        responses.payment(observer, () -> StandingOrderWireMapper.order(orders.get(context.actor(request.getCorporateContextToken()), PaymentWireMapper.uuid(request.getStandingOrderId())), null));
    }
    @Override public void authorizeStandingOrder(AuthorizeStandingOrderRequest request, StreamObserver<StandingOrder> observer) {
        responses.paymentMutation(observer, "STANDING_ORDER_AUTHORIZED", "SIGN", () -> StandingOrderWireMapper.order(orders.authorize(PaymentWireMapper.uuid(request.getClientId()),
                PaymentWireMapper.uuid(request.getStandingOrderId()), PaymentWireMapper.revision(request.hasExpectedRevision(), request.getExpectedRevision()), request.getContentHash(),
                request.getAuthorizationReference(), GrpcRequestContext.workload()), request.getAuthorizationReference()));
    }
}
