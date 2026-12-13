package com.barbrelay.core.monitoring.dto;

import java.time.Instant;
import java.util.UUID;

public record ReplayReceipt(UUID id, UUID eventId, UUID replayOfId, Instant createdAt) {
}
