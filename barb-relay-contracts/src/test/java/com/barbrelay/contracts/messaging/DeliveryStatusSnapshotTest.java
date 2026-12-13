package com.barbrelay.contracts.messaging;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;
import static org.junit.jupiter.api.Assertions.*;

class DeliveryStatusSnapshotTest {
    private final Instant completed = Instant.parse("2026-12-13T00:00:00Z");

    private DeliveryStatusMessage retry(int count, int maximum, Instant next, List<DeliveryStatusMessage.Attempt> attempts) {
        return new DeliveryStatusMessage(4, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                UUID.randomUUID(), UUID.randomUUID(), "RETRY_SCHEDULED", count, count, 503, "HTTP 503",
                next, completed, attempts, maximum);
    }

    private DeliveryStatusMessage.Attempt attempt(int number) {
        return new DeliveryStatusMessage.Attempt(number, 503, "HTTP 503", completed, completed, null, null, false);
    }

    @Test void retryRoundTripIncludesCommittedHistoryBudgetAndNextRetry() {
        var snapshot = retry(2, 5, completed.plusSeconds(30), List.of(attempt(1), attempt(2)));
        snapshot.validate();
        var mapper = JsonMapper.builder().build();
        var decoded = mapper.readValue(mapper.writeValueAsString(snapshot), DeliveryStatusMessage.class);
        decoded.validate();
        assertEquals(snapshot, decoded);
    }

    @Test void rejectsMissingHistoryMissingScheduleAndExhaustedRetryBudget() {
        assertThrows(IllegalArgumentException.class, () -> retry(2, 5, completed.plusSeconds(30), List.of(attempt(2))).validate());
        assertThrows(IllegalArgumentException.class, () -> retry(1, 5, null, List.of(attempt(1))).validate());
        assertThrows(IllegalArgumentException.class, () -> retry(1, 1, completed.plusSeconds(30), List.of(attempt(1))).validate());
        assertThrows(IllegalArgumentException.class, () -> retry(1, 5, completed.minusSeconds(1), List.of(attempt(1))).validate());
    }

    @Test void terminalSnapshotsCannotAdvertiseAnotherRetry() {
        var snapshot = retry(1, 5, completed.plusSeconds(30), List.of(attempt(1)));
        var invalid = new DeliveryStatusMessage(4, snapshot.messageId(), snapshot.deliveryId(), snapshot.eventId(),
                snapshot.applicationId(), snapshot.endpointId(), "DEAD", 1, 1, 503, "HTTP 503",
                snapshot.nextAttemptAt(), completed, snapshot.attempts(), 5);
        assertThrows(IllegalArgumentException.class, invalid::validate);
    }
}
