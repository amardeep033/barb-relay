package com.barbrelay.contracts.messaging;

/** Delivery-state vocabulary shared by commands, completions and projections. */
public final class DeliveryStates {
    public static final String PENDING = "PENDING";
    public static final String RETRY_SCHEDULED = "RETRY_SCHEDULED";
    public static final String SUCCEEDED = "SUCCEEDED";
    public static final String DEAD = "DEAD";

    public static final String CANCELLED = "CANCELLED";
    public static final String DELIVERY_EXPIRED = "DELIVERY_EXPIRED";
    public static final String USER_CANCELLED = "USER_CANCELLED";

    public static boolean terminal(String status) {
        return SUCCEEDED.equals(status) || DEAD.equals(status) || CANCELLED.equals(status);
    }

    private DeliveryStates() {}
}
