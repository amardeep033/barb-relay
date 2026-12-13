package com.barbrelay.delivery.endpoint;

// The command was not sent; retry the same message without spending a webhook attempt.
public class CircuitOpenDeferredException extends RuntimeException {
    public CircuitOpenDeferredException() {
        super("Endpoint circuit is open");
    }
}
