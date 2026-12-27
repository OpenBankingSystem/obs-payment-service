package ua.obs.payment.transport;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import io.grpc.Context;
import io.grpc.Status;
import io.grpc.stub.StreamObserver;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import ua.obs.payment.api.v1.*;
import ua.obs.payment.application.PaymentOperations;
import ua.obs.payment.application.PaymentReads;
import ua.obs.payment.application.PayrollPaymentOperations;
import ua.obs.payment.audit.ServiceAudit;
import ua.obs.payment.domain.PaymentActor;
import ua.obs.payment.domain.PaymentProblem;
import ua.obs.payment.domain.PaymentSnapshot;
import ua.obs.payment.integration.PaymentAccess;

class PaymentGrpcEndpointTest {
    static final String WORKLOAD = "spiffe://obs.test/delegate";
    final PaymentOperations operations = mock(PaymentOperations.class);
    final PaymentReads reads = mock(PaymentReads.class);
    final PaymentAccess access = mock(PaymentAccess.class);
    final PaymentGrpcEndpoint endpoint = auditedEndpoint();
    private PaymentGrpcEndpoint auditedEndpoint() {
        var audit = mock(ServiceAudit.class);
        return new PaymentGrpcEndpoint(operations, reads, mock(PayrollPaymentOperations.class),
                new GrpcRequestContext(access, audit), new GrpcResponseWriter(audit));
    }
    final UUID paymentId = UUID.randomUUID();
    final PaymentActor actor = new PaymentActor(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), "token", WORKLOAD);

    @BeforeEach void authenticate() { when(access.authenticate("token", WORKLOAD)).thenReturn(actor); }

    @Test void workloadAuthenticationCannotBeReplacedWithUserToken() {
        var response = new Response<Payment>();
        endpoint.readPayment(ReadPaymentRequest.newBuilder().setCorporateContextToken("token").setPaymentId(paymentId.toString()).build(), response);
        assertError(response, Status.Code.UNAUTHENTICATED, "WORKLOAD_AUTHENTICATION_REQUIRED");
        verifyNoInteractions(access, operations, reads);
    }

    @Test void delegatedCreatePassesOnlyIdentityResolvedByAuthAndPreservesDraftAbsence() {
        var domain = new ua.obs.payment.domain.PaymentData(ua.obs.payment.domain.PaymentType.DOMESTIC, null, null, null, null,
                null, null, null, null, null, List.of(), null, null, null);
        var snapshot = snapshot(domain);
        when(operations.create(actor, "create-key", domain)).thenReturn(snapshot);
        var response = new Response<Payment>();
        inWorkload(() -> endpoint.createPayment(CreatePaymentRequest.newBuilder().setCorporateContextToken("token")
                .setIdempotencyKey("create-key").setData(PaymentData.newBuilder().setType(PaymentType.PAYMENT_TYPE_DOMESTIC)).build(), response));
        assertThat(response.error).isNull();
        assertThat(response.completed).isTrue();
        assertThat(response.value.getClientId()).isEqualTo(actor.clientId().toString());
        assertThat(response.value.getData().hasAmountMinor()).isFalse();
        verify(access).authenticate("token", WORKLOAD);
        verify(operations).create(actor, "create-key", domain);
    }

    @Test void revisionsAndNestedPaymentDataMustBePresentBeforeCoreCanMutate() {
        var missingData = new Response<Payment>();
        inWorkload(() -> endpoint.createPayment(CreatePaymentRequest.newBuilder().setCorporateContextToken("token").build(), missingData));
        assertError(missingData, Status.Code.INVALID_ARGUMENT, "INVALID_REQUEST");
        var missingRevision = new Response<Payment>();
        inWorkload(() -> endpoint.markReady(PaymentMutationRequest.newBuilder().setCorporateContextToken("token")
                .setPaymentId(paymentId.toString()).setIdempotencyKey("key").build(), missingRevision));
        assertError(missingRevision, Status.Code.INVALID_ARGUMENT, "INVALID_REQUEST");
        var negativeRevision = new Response<Payment>();
        inWorkload(() -> endpoint.markReady(PaymentMutationRequest.newBuilder().setCorporateContextToken("token")
                .setPaymentId(paymentId.toString()).setExpectedRevision(-1).setIdempotencyKey("key").build(), negativeRevision));
        assertError(negativeRevision, Status.Code.INVALID_ARGUMENT, "INVALID_REQUEST");
        var malformedData = new Response<Payment>();
        inWorkload(() -> endpoint.createPayment(CreatePaymentRequest.newBuilder().setCorporateContextToken("token")
                .setData(PaymentData.getDefaultInstance()).build(), malformedData));
        assertError(malformedData, Status.Code.INVALID_ARGUMENT, "INVALID_REQUEST");
        verifyNoInteractions(operations);
    }

    @Test void rejectsBlankAndWhitespaceCorporateTokensWithoutCallingAuth() {
        for (String token : List.of("", "bad token", "token\n")) {
            var response = new Response<Payment>();
            inWorkload(() -> endpoint.readPayment(ReadPaymentRequest.newBuilder().setCorporateContextToken(token)
                    .setPaymentId(paymentId.toString()).build(), response));
            assertError(response, Status.Code.UNAUTHENTICATED, "INVALID_ACCESS_TOKEN");
        }
        verifyNoInteractions(access, operations, reads);
    }

    @Test void mapsLifecyclePreconditionsAndRevisionConflictsDistinctlyAndHidesUnexpectedDetails() {
        var request = ReadPaymentRequest.newBuilder().setCorporateContextToken("token").setPaymentId(paymentId.toString()).build();
        doThrow(new PaymentProblem(409, "INVALID_PAYMENT_STATE")).when(reads).get(actor, paymentId);
        var state = new Response<Payment>(); inWorkload(() -> endpoint.readPayment(request, state));
        assertError(state, Status.Code.FAILED_PRECONDITION, "INVALID_PAYMENT_STATE");
        doThrow(new PaymentProblem(409, "REVISION_CONFLICT")).when(reads).get(actor, paymentId);
        var revision = new Response<Payment>(); inWorkload(() -> endpoint.readPayment(request, revision));
        assertError(revision, Status.Code.ABORTED, "REVISION_CONFLICT");
        doThrow(new IllegalStateException("private database connection and token")).when(reads).get(actor, paymentId);
        var unexpected = new Response<Payment>(); inWorkload(() -> endpoint.readPayment(request, unexpected));
        assertError(unexpected, Status.Code.INTERNAL, "INTERNAL_ERROR");
    }

    @Test void trustedAuthorizationBindsExactClientRevisionHashAndWorkloadWithoutDelegatedToken() {
        var domain = new ua.obs.payment.domain.PaymentData(ua.obs.payment.domain.PaymentType.DOMESTIC, null, null, null, null,
                null, null, null, null, null, List.of(), null, null, null);
        String hash = "a".repeat(64);
        String authorizer = "spiffe://obs.test/authorizer";
        when(operations.authorize(actor.clientId(), paymentId, 7, hash, "verified-reference", "key", authorizer)).thenReturn(snapshot(domain));
        var response = new Response<Payment>();
        Context.current().withValue(PaymentWorkloadGuard.IDENTITY, authorizer).run(() -> endpoint.authorizePayment(
                AuthorizePaymentRequest.newBuilder().setClientId(actor.clientId().toString()).setPaymentId(paymentId.toString())
                        .setExpectedRevision(7).setContentHash(hash).setAuthorizationReference("verified-reference").setIdempotencyKey("key").build(), response));
        assertThat(response.error).isNull();
        verify(operations).authorize(actor.clientId(), paymentId, 7, hash, "verified-reference", "key", authorizer);
        verifyNoInteractions(access);
    }

    private PaymentSnapshot snapshot(ua.obs.payment.domain.PaymentData data) {
        return new PaymentSnapshot(paymentId, actor.clientId(), actor.userId(), data, ua.obs.payment.domain.PaymentState.DRAFT,
                1, "a".repeat(64), null, null, null, Instant.now(), Instant.now());
    }
    private static void inWorkload(Runnable call) { Context.current().withValue(PaymentWorkloadGuard.IDENTITY, WORKLOAD).run(call); }
    private static void assertError(Response<?> response, Status.Code code, String description) {
        assertThat(response.error).isNotNull();
        assertThat(response.completed).isFalse();
        assertThat(response.value).isNull();
        assertThat(Status.fromThrowable(response.error).getCode()).isEqualTo(code);
        assertThat(Status.fromThrowable(response.error).getDescription()).isEqualTo(description);
    }
    static class Response<T> implements StreamObserver<T> {
        T value; Throwable error; boolean completed;
        @Override public void onNext(T value) { this.value = value; }
        @Override public void onError(Throwable error) { this.error = error; }
        @Override public void onCompleted() { completed = true; }
    }
}
