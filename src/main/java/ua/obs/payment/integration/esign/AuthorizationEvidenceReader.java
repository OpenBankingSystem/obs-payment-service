package ua.obs.payment.integration.esign;

import java.util.UUID;
import ua.obs.payment.integration.esignwire.AuthorizationEvidence;

/** Trusted machine reader; no user token or client-provided evidence is accepted. */
public interface AuthorizationEvidenceReader {
    AuthorizationEvidence read(UUID clientId, UUID requestId);
}
