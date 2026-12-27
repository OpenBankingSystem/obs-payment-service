package ua.obs.payment.domain;

import java.util.List;
import java.util.UUID;

/** Route of a SWIFT payment, newest step first. The status is that of the latest reported step. */
public record SwiftTracking(UUID paymentId, UUID uetr, SwiftTrackingStatus status, List<SwiftTrackingEvent> events) {
    public SwiftTracking { events = List.copyOf(events); }
}
