package ua.obs.payment.transport;

import io.grpc.stub.StreamObserver;
import org.springframework.stereotype.Service;
import ua.obs.payment.api.v1.*;
import ua.obs.payment.application.SwiftTrackingOperations;

@Service
public class SwiftTrackingGrpcEndpoint extends PaymentSwiftTrackingServiceGrpc.PaymentSwiftTrackingServiceImplBase {
    private final SwiftTrackingOperations tracking;
    private final GrpcRequestContext context;
    private final GrpcResponseWriter responses;

    public SwiftTrackingGrpcEndpoint(SwiftTrackingOperations tracking, GrpcRequestContext context, GrpcResponseWriter responses) {
        this.tracking = tracking; this.context = context; this.responses = responses;
    }

    @Override public void getSwiftTracking(GetSwiftTrackingRequest request, StreamObserver<SwiftTracking> observer) {
        responses.payment(observer, () -> SwiftTrackingWireMapper.tracking(tracking.get(
                context.actor(request.getCorporateContextToken()), PaymentWireMapper.uuid(request.getPaymentId()))));
    }

    @Override public void recordSwiftTracking(RecordSwiftTrackingRequest request, StreamObserver<SwiftTrackingEvent> observer) {
        responses.paymentMutation(observer, "PAYMENT_SWIFT_TRACKED", "UPDATE", () -> SwiftTrackingWireMapper.event(
                tracking.record(SwiftTrackingWireMapper.command(request), GrpcRequestContext.workload())));
    }
}
