package com.barbrelay.delivery.delivery.dto;

import com.barbrelay.contracts.messaging.DeliveryStatusMessage;
import java.util.List;

public record DeliveryCompletionPage(List<DeliveryStatusMessage> items) {}
