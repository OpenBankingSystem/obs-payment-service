package ua.obs.payment.web;

import java.util.UUID;
import org.springframework.web.bind.annotation.*;
import ua.obs.payment.application.SwiftTrackingOperations;
import ua.obs.payment.domain.PaymentActor;
import ua.obs.payment.domain.SwiftTracking;
import ua.obs.payment.integration.security.CurrentUser;

@RestController
@RequestMapping("/api/v1/payments/{paymentId}/swift-tracking")
public class SwiftTrackingController {
    private final SwiftTrackingOperations tracking;
    public SwiftTrackingController(SwiftTrackingOperations tracking) { this.tracking = tracking; }

    @GetMapping
    public SwiftTracking get(@CurrentUser PaymentActor actor, @PathVariable UUID paymentId) {
        return tracking.get(actor, paymentId);
    }
}
