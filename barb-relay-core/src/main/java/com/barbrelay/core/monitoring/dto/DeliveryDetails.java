package com.barbrelay.core.monitoring.dto;

import tools.jackson.databind.JsonNode;
import java.util.List;

public record DeliveryDetails(DeliverySummary delivery, JsonNode requestBody, List<DeliveryAttempt> attempts) {
}
