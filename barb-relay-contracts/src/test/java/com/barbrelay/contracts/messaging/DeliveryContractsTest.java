package com.barbrelay.contracts.messaging;

import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class DeliveryContractsTest {
    private final ObjectMapper mapper = JsonMapper.builder().build();

    @Test
    void readsPersistedMessagesFromBeforeTheJacksonUpgrade() {
        String dispatch = """
                {"schemaVersion":1,"messageId":"00000000-0000-0000-0000-000000000001",
                 "deliveryId":"00000000-0000-0000-0000-000000000002",
                 "eventId":"00000000-0000-0000-0000-000000000003",
                 "applicationId":"00000000-0000-0000-0000-000000000004",
                 "endpointId":"00000000-0000-0000-0000-000000000005",
                 "eventType":"order.created","url":"https://example.com/webhook","body":"{}",
                 "signingSecretEncrypted":"encrypted-secret","signingSecretVersion":1,
                 "rateLimitPerSecond":10,"concurrencyLimit":4,"timeoutMs":1000,
                 "maxAttempts":3,"attemptNumber":1,"createdAt":"2026-12-01T10:00:00.123456Z"}
                """;
        var command = mapper.readValue(dispatch, DeliveryCommand.class);
        command.validate();
        assertNull(command.replayOfId());
        assertEquals(Instant.parse("2026-12-01T10:00:00.123456Z"), command.createdAt());
        assertEquals(command.createdAt().toString(), mapper.readTree(mapper.writeValueAsString(command))
                .path("createdAt").asString());

        String completion = """
                {"schemaVersion":2,"messageId":"00000000-0000-0000-0000-000000000006",
                 "deliveryId":"00000000-0000-0000-0000-000000000002",
                 "eventId":"00000000-0000-0000-0000-000000000003",
                 "applicationId":"00000000-0000-0000-0000-000000000004",
                 "endpointId":"00000000-0000-0000-0000-000000000005",
                 "status":"SUCCEEDED","attemptCount":1,"sequence":1,"httpStatus":200,
                 "error":null,"nextAttemptAt":null,"updatedAt":"2026-12-01T10:00:01.123456Z",
                 "attempts":[{"attemptNumber":1,"httpStatus":200,"error":null,
                 "startedAt":"2026-12-01T10:00:00.123456Z","completedAt":"2026-12-01T10:00:01.123456Z",
                 "responseBody":"ok","contentType":"text/plain","responseTruncated":false}]}
                """;
        var status = mapper.readValue(completion, DeliveryStatusMessage.class);
        status.validate();
        assertEquals(command.deliveryId(), status.deliveryId());
        assertEquals(Instant.parse("2026-12-01T10:00:01.123456Z"), status.updatedAt());
        assertEquals(status.updatedAt(), status.attempts().getFirst().completedAt());
    }

    @Test
    void dispatchJsonRoundTripAndRetryPreserveAcceptedSnapshot() throws Exception {
        var command = new DeliveryCommand(1, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                UUID.randomUUID(), UUID.randomUUID(), "order.created", "https://example.com/webhook", "{}",
                "encrypted-secret", 1, 10, 4, 1000, 3, 1, Instant.EPOCH, UUID.randomUUID());
        var json = mapper.writeValueAsString(command);
        var decoded = mapper.readValue(json, DeliveryCommand.class);
        decoded.validate();
        assertEquals(command, decoded);
        var retry = decoded.forAttempt(2);
        retry.validate();
        assertNotEquals(command.messageId(), retry.messageId());
        assertEquals(command.deliveryId(), retry.deliveryId());
        assertEquals(command.replayOfId(), retry.replayOfId());
        assertEquals(command.body(), retry.body());
        assertEquals(command.signingSecretEncrypted(), retry.signingSecretEncrypted());
        assertEquals(command.createdAt(), retry.createdAt());
        assertEquals(2, retry.attemptNumber());
        assertFalse(json.contains("com.barbrelay"));
    }

    @Test
    void completionJsonRoundTripRetainsAttemptsAndRejectsNonterminalState() throws Exception {
        var attempt = new DeliveryStatusMessage.Attempt(1, 200, null, Instant.EPOCH, Instant.EPOCH,
                "ok", "text/plain", false);
        var completion = new DeliveryStatusMessage(2, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                UUID.randomUUID(), UUID.randomUUID(), DeliveryStates.SUCCEEDED, 1, 1, 200, null, null,
                Instant.EPOCH, List.of(attempt));
        var decoded = mapper.readValue(mapper.writeValueAsString(completion), DeliveryStatusMessage.class);
        decoded.validate();
        assertEquals(completion, decoded);
        var invalid = new DeliveryStatusMessage(2, completion.messageId(), completion.deliveryId(),
                completion.eventId(), completion.applicationId(), completion.endpointId(), DeliveryStates.RETRY_SCHEDULED,
                1, 1, 200, null, null, Instant.EPOCH, List.of(attempt));
        assertThrows(IllegalArgumentException.class, invalid::validate);
    }
}
