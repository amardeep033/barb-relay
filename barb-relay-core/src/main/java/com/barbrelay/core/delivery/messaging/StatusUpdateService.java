package com.barbrelay.core.delivery.messaging;

import com.barbrelay.contracts.messaging.DeliveryStatusMessage;

import com.barbrelay.contracts.telemetry.TraceContext;
import com.barbrelay.core.delivery.persistence.DeliveryProjectionStore;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class StatusUpdateService {
    private final DeliveryProjectionStore store;

    public StatusUpdateService(DeliveryProjectionStore store) {
        this.store = store;
    }

    @Transactional
    public void apply(DeliveryStatusMessage message) {
        TraceContext.delivery(message.eventId(), message.deliveryId());
        TraceContext.scope(message.applicationId(), message.endpointId());
        store.applyStatus(message);
    }
}
