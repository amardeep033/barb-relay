package com.barbrelay.delivery.delivery.dto;

import com.barbrelay.contracts.messaging.DeliveryCommand;
import java.util.UUID;

public record DeliveryRecord(
        UUID id, DeliveryCommand command, String status, int attempts, long sequence) {}
