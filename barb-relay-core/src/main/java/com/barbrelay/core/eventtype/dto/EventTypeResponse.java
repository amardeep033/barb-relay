package com.barbrelay.core.eventtype.dto;

import com.barbrelay.core.eventtype.EventType;
import java.time.Instant;
import java.util.UUID;

public record EventTypeResponse(UUID id, UUID applicationId, String name, String description, Instant createdAt,
        boolean active) {
    public static EventTypeResponse from(EventType value) {
        return new EventTypeResponse(value.getId(), value.getApplicationId(), value.getName(), value.getDescription(),
                value.getCreatedAt(), value.isActive());
    }
}
