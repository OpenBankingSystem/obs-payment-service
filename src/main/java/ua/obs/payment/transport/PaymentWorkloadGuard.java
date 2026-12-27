package ua.obs.payment.transport;

import io.grpc.Context;
import io.grpc.Contexts;
import io.grpc.Grpc;
import io.grpc.Metadata;
import io.grpc.ServerCall;
import io.grpc.ServerCallHandler;
import io.grpc.ServerInterceptor;
import io.grpc.Status;
import java.security.cert.X509Certificate;
import java.util.Set;
import java.util.TreeSet;
import org.springframework.core.annotation.Order;
import org.springframework.grpc.server.GlobalServerInterceptor;
import org.springframework.stereotype.Component;

@Component
@GlobalServerInterceptor
@Order(-100)
public final class PaymentWorkloadGuard implements ServerInterceptor {
    public static final Context.Key<String> IDENTITY = Context.key("payment-workload-identity");
    private static final String SERVICE = "obs.payment.v1.PaymentService/";
    private static final String BACKOFFICE = "obs.payment.v1.PaymentBackofficeService/";
    private static final String STANDING_ORDERS = "obs.payment.v1.PaymentStandingOrderService/";
    private static final String SWIFT_TRACKING = "obs.payment.v1.PaymentSwiftTrackingService/";
    private static final String ACCOUNT_OPERATIONS = "obs.payment.v1.PaymentAccountOperationsService/";
    private final WorkloadPermissions permissions;
    private final ua.obs.payment.audit.ServiceAudit auditEvents;

    public PaymentWorkloadGuard(WorkloadPermissions permissions, ua.obs.payment.audit.ServiceAudit auditEvents) { this.auditEvents=auditEvents; this.permissions = permissions; }

    @Override
    public <Q, A> ServerCall.Listener<Q> interceptCall(ServerCall<Q, A> call, Metadata metadata,
                                                     ServerCallHandler<Q, A> next) {
        String peer = verifiedPeer(call);
        Status denial = peer == null ? Status.UNAUTHENTICATED
                : (!allowed(peer, call.getMethodDescriptor().getFullMethodName()) ? Status.PERMISSION_DENIED : null);
        if (denial != null) {
            var action=mutation(call.getMethodDescriptor().getFullMethodName());
            if (action!=null) auditEvents.denied(peer==null?ua.obs.payment.audit.AuditContext.anonymous("API"):ua.obs.payment.audit.AuditContext.workload(peer),action[0],action[1],peer==null?"WORKLOAD_AUTHENTICATION_REQUIRED":"WORKLOAD_ACCESS_DENIED");
            call.close(denial.withDescription("WORKLOAD_ACCESS_REJECTED"), new Metadata());
            return new ServerCall.Listener<>() {};
        }
        return Contexts.interceptCall(Context.current().withValue(IDENTITY, peer), call, metadata, next);
    }

    boolean allowed(String peer, String method) {
        Set<String> callers = switch (method) {
            case SERVICE + "CreatePayment", SERVICE + "CreateUahPayment", SERVICE + "ReplacePayment", SERVICE + "ReadPayment", SERVICE + "ListPayments",
                    SERVICE + "ValidatePayment", SERVICE + "MarkReady", SERVICE + "SubmitPayment", SERVICE + "CancelPayment",
                    SERVICE + "RetryPayment", SERVICE + "ListHistory",
                    ACCOUNT_OPERATIONS + "ListAccountOperations", ACCOUNT_OPERATIONS + "SummarizeAccountOperations",
                    STANDING_ORDERS + "ReadStandingOrder", SWIFT_TRACKING + "GetSwiftTracking" -> permissions.delegatedCallers();
            case SERVICE + "CreatePayrollDraft", SERVICE + "ReadPayrollDraft" -> permissions.payrollCreators();
            case SERVICE + "AuthorizePayment", STANDING_ORDERS + "AuthorizeStandingOrder" -> permissions.authorizers();
            case SERVICE + "UpdateBankStatus", ACCOUNT_OPERATIONS + "RecordAccountOperation",
                    SWIFT_TRACKING + "RecordSwiftTracking" -> permissions.bankUpdaters();
            case BACKOFFICE + "ReadPayment", BACKOFFICE + "ListPayments", BACKOFFICE + "ListHistory" -> permissions.backofficeReaders();
            case "obs.payment.v1.PaymentBudgetService/ListBudgetPayments" -> permissions.budgetReaders();
            default -> Set.of();
        };
        return peer != null && callers.contains(peer);
    }

    private static String verifiedPeer(ServerCall<?, ?> call) {
        try {
            var tls = call.getAttributes().get(Grpc.TRANSPORT_ATTR_SSL_SESSION);
            if (tls == null) return null;
            var certificates = tls.getPeerCertificates();
            if (certificates.length == 0 || !(certificates[0] instanceof X509Certificate certificate)) return null;
            certificate.checkValidity();
            var alternatives = certificate.getSubjectAlternativeNames();
            if (alternatives == null) return null;
            var identities = new TreeSet<String>();
            for (var entry : alternatives) {
                if (entry.size() != 2 || !Integer.valueOf(6).equals(entry.getFirst())
                        || !(entry.get(1) instanceof String value)) continue;
                if (WorkloadPermissions.validIdentity(value)) identities.add(value);
            }
            return identities.size() == 1 ? identities.first() : null;
        } catch (Exception exception) { return null; }
    }

    private static String[] mutation(String fullMethod) {
        String method=fullMethod.substring(fullMethod.lastIndexOf('/')+1);
        return switch(method) {
            case "CreatePayment" -> new String[]{"PAYMENT_CREATED","CREATE"};
            case "CreateUahPayment" -> new String[]{"PAYMENT_CREATED","CREATE"};
            case "CreatePayrollDraft" -> new String[]{"PAYROLL_PAYMENT_CREATED","CREATE"};
            case "ReplacePayment" -> new String[]{"PAYMENT_REPLACED","UPDATE"};
            case "MarkReady" -> new String[]{"PAYMENT_READY","UPDATE"};
            case "SubmitPayment" -> new String[]{"PAYMENT_SUBMITTED","SUBMIT"};
            case "CancelPayment" -> new String[]{"PAYMENT_CANCELLED","CANCEL"};
            case "RetryPayment" -> new String[]{"PAYMENT_RETRIED","SUBMIT"};
            case "AuthorizePayment" -> new String[]{"PAYMENT_AUTHORIZED","SIGN"};
            case "AuthorizeStandingOrder" -> new String[]{"STANDING_ORDER_AUTHORIZED","SIGN"};
            case "UpdateBankStatus" -> new String[]{"PAYMENT_BANK_STATUS_CHANGED","UPDATE"};
            case "RecordSwiftTracking" -> new String[]{"PAYMENT_SWIFT_TRACKED","UPDATE"};
            case "RecordAccountOperation" -> new String[]{"ACCOUNT_OPERATION_RECORDED","CREATE"};
            default -> null;
        };
    }
}
