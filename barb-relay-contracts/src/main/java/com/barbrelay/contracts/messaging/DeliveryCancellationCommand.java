package com.barbrelay.contracts.messaging;

import java.util.UUID;

/** Durable cancellation intent includes the accepted snapshot so it can precede dispatch. */
public record DeliveryCancellationCommand(int schemaVersion, String commandType, UUID messageId, DeliveryCommand delivery) {
    public static final String TYPE = "CANCEL";

    public void validate() {
        if (schemaVersion != 1 || !TYPE.equals(commandType) || messageId == null || delivery == null)
            throw new IllegalArgumentException("Invalid cancellation command");
        delivery.validate();
    }
}
