package ua.obs.payment.audit;

import jakarta.servlet.*;
import jakarta.servlet.http.*;
import java.io.IOException;
import org.springframework.web.filter.OncePerRequestFilter;

/** Covers mapped mutation failures before controller invocation; never reads headers, query strings or bodies. */
public class AuditHttpFailureFilter extends OncePerRequestFilter {
    public static final String CONTEXT=AuditHttpFailureFilter.class.getName()+".context";
    public static final String BUSINESS_COMMITTED=AuditHttpFailureFilter.class.getName()+".committed";
    public static final String RECORDED=AuditHttpFailureFilter.class.getName()+".recorded";
    private final AuditTrail audit;
    private static final org.slf4j.Logger LOG=org.slf4j.LoggerFactory.getLogger(AuditHttpFailureFilter.class);
    public AuditHttpFailureFilter(AuditTrail audit) { this.audit=audit; }
    public static void capture(HttpServletRequest request,Object principal) {
        AuditContext context=null;
        if (principal instanceof ua.obs.payment.domain.PaymentActor identity)
            context=AuditContext.customer(identity.userId(),identity.profileId(),identity.clientId(),identity.sessionId(),request.getRequestURI().startsWith("/api/mobile/")?"MOBILE":"WEB");
        if (context!=null) request.setAttribute(CONTEXT,context);
    }
    @Override protected void doFilterInternal(HttpServletRequest request,HttpServletResponse response,FilterChain chain) throws ServletException,IOException {
        Action action=action(request.getMethod(),request.getRequestURI());
        if (action==null) { chain.doFilter(request,response); return; }
        try { chain.doFilter(request,response); }
        finally {
            int status=response.getStatus();
            if (status>=400 && !Boolean.TRUE.equals(request.getAttribute(RECORDED)) && !Boolean.TRUE.equals(request.getAttribute(BUSINESS_COMMITTED))) {
                AuditContext context=request.getAttribute(CONTEXT) instanceof AuditContext verified?verified:AuditContext.anonymous("WEB");
                String reason=switch(status) { case 401 -> "AUTHENTICATION_REQUIRED";case 403 -> "ACCESS_DENIED";case 409 -> "CONFLICT";case 422 -> "INVALID_MUTATION";case 503 -> "SERVICE_UNAVAILABLE";default -> status<500?"INVALID_REQUEST":"INTERNAL_ERROR"; };
                try { audit.failure(context,action.action(),action.operation(),null,null,reason,status==401||status==403);request.setAttribute(RECORDED,true); }
                catch(RuntimeException unavailable) { LOG.warn("Audit failure unavailable for action {} status {}",action.action(),status); }
            }
        }
    }
    record Action(String action,String operation) {}
    static Action action(String method,String path) {
        if (method.equals("POST") && path.matches("/api/v1/payments(?:/uah)?")) return new Action("PAYMENT_CREATED","CREATE");
        if (method.equals("PUT") && path.matches("/api/v1/payments/[^/]+")) return new Action("PAYMENT_REPLACED","UPDATE");
        if (method.equals("POST") && path.matches("/api/v1/payments/[^/]+/ready")) return new Action("PAYMENT_READY","UPDATE");
        if (method.equals("POST") && path.matches("/api/v1/payments/[^/]+/submit")) return new Action("PAYMENT_SUBMITTED","SUBMIT");
        if (method.equals("POST") && path.matches("/api/v1/payments/[^/]+/retry")) return new Action("PAYMENT_RETRIED","SUBMIT");
        if (method.equals("POST") && path.matches("/api/v1/payments/[^/]+/cancel")) return new Action("PAYMENT_CANCELLED","CANCEL");
        return null;
    }
}
