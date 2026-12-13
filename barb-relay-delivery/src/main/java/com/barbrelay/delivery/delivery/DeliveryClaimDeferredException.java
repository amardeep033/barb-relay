package com.barbrelay.delivery.delivery;

/** Another worker owns the delivery, or this worker no longer owns a valid lease. */
public class DeliveryClaimDeferredException extends RuntimeException {
    public DeliveryClaimDeferredException() {
        super("Delivery claim is active or ownership expired");
    }
}
