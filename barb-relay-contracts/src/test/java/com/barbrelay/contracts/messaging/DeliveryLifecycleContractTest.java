package com.barbrelay.contracts.messaging;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class DeliveryLifecycleContractTest {
    private DeliveryStatusMessage completion(int version, String status, String reason, int attempts) {
        return new DeliveryStatusMessage(version, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                UUID.randomUUID(), UUID.randomUUID(), status, attempts, 1, null, reason, null, Instant.now(), List.of());
    }

    @Test void onlyExplicitControlledOutcomesCanHaveZeroAttempts() {
        assertDoesNotThrow(() -> completion(3, "DEAD", "DELIVERY_EXPIRED", 0).validate());
        assertDoesNotThrow(() -> completion(3, "CANCELLED", "USER_CANCELLED", 0).validate());
        assertThrows(IllegalArgumentException.class, () -> completion(2, "DEAD", "DELIVERY_EXPIRED", 0).validate());
        assertThrows(IllegalArgumentException.class, () -> completion(3, "SUCCEEDED", null, 0).validate());
        assertThrows(IllegalArgumentException.class, () -> completion(3, "DEAD", "HTTP 503", 0).validate());
        assertThrows(IllegalArgumentException.class, () -> completion(3, "CANCELLED", "HTTP 503", 0).validate());
    }
}
