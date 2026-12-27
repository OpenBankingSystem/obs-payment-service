package ua.obs.payment.domain;

/** ISO 20022 / SWIFT gpi codes reported by banks along the route. */
public enum SwiftTrackingStatus { SENT, ACSP, PDNG, ACCC, RJCT, RETN }
