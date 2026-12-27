package ua.obs.payment.domain;

/** ALL is a read filter only; a posted operation is incoming or outgoing. */
public enum OperationDirection { ALL, INCOMING, OUTGOING }
