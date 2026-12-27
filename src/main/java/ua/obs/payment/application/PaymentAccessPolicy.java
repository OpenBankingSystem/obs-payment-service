package ua.obs.payment.application;

import java.util.UUID;
import ua.obs.payment.domain.PaymentActor;
import ua.obs.payment.domain.PaymentProblem;
import ua.obs.payment.integration.PaymentAccess;

/** Shared actor checks for payment commands and queries. */
final class PaymentAccessPolicy {
    private PaymentAccessPolicy() { }

    static void require(PaymentAccess access, PaymentActor actor, String feature, String action, UUID resource) {
        if (actor == null || actor.clientId() == null || actor.userId() == null || actor.profileId() == null)
            throw new PaymentProblem(401, "UNAUTHENTICATED");
        access.require(actor, feature, action, resource == null ? actor.clientId().toString() : resource.toString());
    }
}
