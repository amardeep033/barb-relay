package com.barbrelay.core.monitoring;

import com.barbrelay.contracts.messaging.DeliveryStates;

import com.barbrelay.core.common.DomainValues;
import com.barbrelay.core.monitoring.dto.DeliveryDetails;
import com.barbrelay.core.monitoring.dto.DeliverySummary;
import com.barbrelay.core.monitoring.dto.EventSummary;
import com.barbrelay.core.monitoring.dto.MonitoringSummary;
import com.barbrelay.core.monitoring.dto.ReplayReceipt;

import com.barbrelay.core.common.security.ApplicationAuthorization;
import com.barbrelay.core.auth.access.ResourceAccess;
import com.barbrelay.contracts.messaging.RabbitMqTopology;
import com.barbrelay.core.common.dto.PageResult;
import com.barbrelay.core.common.search.ListSearch;
import com.barbrelay.contracts.messaging.DeliveryCommand;
import com.barbrelay.core.delivery.outbox.Outbox;
import com.barbrelay.core.endpoint.EndpointDeliveryReader;
import com.barbrelay.core.delivery.persistence.DeliveryProjectionStore;
import com.barbrelay.core.eventtype.EventTypeRepository;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.beans.factory.annotation.Value;
import jakarta.annotation.PostConstruct;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
@Transactional(readOnly = true)
public class MonitoringService {
    private final ApplicationAuthorization authorization;
    private final ResourceAccess access;
    private final MonitoringStore store;
    private final DeliveryProjectionStore deliveries;
    private final EndpointDeliveryReader endpoints;
    private final EventTypeRepository types;
    private final Outbox outbox;
    @Value("${app.delivery.max-age-seconds:86400}")
    private long deliveryMaxAgeSeconds = 86400;

    @PostConstruct
    void validateDeliveryLifetime() {
        if (deliveryMaxAgeSeconds < 1) throw new IllegalArgumentException("Delivery lifetime must be positive");
    }

    public MonitoringService(ApplicationAuthorization authorization, ResourceAccess access, MonitoringStore store,
            DeliveryProjectionStore deliveries,
            EndpointDeliveryReader endpoints, EventTypeRepository types, Outbox outbox) {
        this.authorization = authorization;
        this.access = access;
        this.store = store;
        this.deliveries = deliveries;
        this.endpoints = endpoints;
        this.types = types;
        this.outbox = outbox;
    }

    @PreAuthorize("@applicationAuthorization.allowed(#app_id)")
    public PageResult<EventSummary> events(UUID app_id, String api_key, String status, String searchQuery, int page,
            int size) {
        validate(status, searchQuery, page, size, Set.of(DeliveryStates.PENDING, DeliveryStates.SUCCEEDED, DomainValues.FAILED, DomainValues.NO_SUBSCRIBERS));
        return store.events(app_id, status, searchQuery, page, size);
    }

    @PreAuthorize("@applicationAuthorization.allowed(#app_id)")
    public PageResult<DeliverySummary> deliveries(UUID app_id, String api_key, String status, String searchQuery,
            UUID event_id, UUID endpoint_id, boolean include_replayed, int page, int size) {
        validate(status, searchQuery, page, size, Set.of(DeliveryStates.PENDING, DeliveryStates.RETRY_SCHEDULED, DeliveryStates.SUCCEEDED, DeliveryStates.DEAD, DeliveryStates.CANCELLED));
        return store.deliveries(app_id, status, searchQuery, event_id, endpoint_id, include_replayed, page, size);
    }

    @PreAuthorize("@applicationAuthorization.allowed(#app_id)")
    public DeliveryDetails delivery(UUID app_id, UUID delivery_id, String api_key) {
        var delivery = store.delivery(app_id, delivery_id).orElseThrow(() -> ResourceAccess.notFound("Delivery"));
        return new DeliveryDetails(delivery, store.requestBody(delivery_id), store.attempts(delivery_id));
    }

    @Transactional
    @PreAuthorize("@applicationAuthorization.allowed(#app_id)")
    public ReplayReceipt replay(UUID app_id, UUID source_delivery_id, String api_key, String idempotency_key) {
        if (idempotency_key == null || idempotency_key.isBlank() || idempotency_key.length() > 200)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Idempotency-Key must contain 1–200 characters");

        access.lockedApplication(app_id);

        // Revalidate access after locking so replay cannot race with credential or permission changes.
        authorization.authorize(app_id, api_key);

        var existing = store.replay(app_id, idempotency_key, source_delivery_id);
        if (existing.isPresent())
            return existing.get();

        store.lock(app_id, source_delivery_id);

        var original = store.delivery(app_id, source_delivery_id).orElseThrow(() -> ResourceAccess.notFound("Delivery"));

        if (!original.canReplay())
            throw new ResponseStatusException(HttpStatus.CONFLICT, original.replayReason());

        var endpoint = endpoints.findByIdAndApplicationId(original.endpointId(), app_id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT, "Endpoint has been deleted"));

        UUID type_id = store.eventTypeId(original.eventId());
        if (!types.findByIdAndApplicationId(type_id, app_id).isPresent())
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Event type has been deleted");

        UUID delivery_id = UUID.randomUUID(), message_id = UUID.randomUUID();
        Instant at = Instant.now().truncatedTo(ChronoUnit.MICROS);
        String body = store.rawBody(source_delivery_id);
        deliveries.delivery(delivery_id, original.eventId(), app_id, endpoint.id(), endpoint.url(), source_delivery_id, endpoint.maxAttempts());
        var command = new DeliveryCommand(1, message_id, delivery_id, original.eventId(), app_id, endpoint.id(),
                original.eventType(), endpoint.url(), body,
                endpoint.signingSecretEncrypted(), endpoint.signingSecretVersion(), endpoint.rateLimitPerSecond(),
                endpoint.concurrencyLimit(), endpoint.timeoutMs(), endpoint.maxAttempts(), 1, at, source_delivery_id).withExpiresAt(at.plusSeconds(deliveryMaxAgeSeconds));
        command.validate();
        outbox.enqueue(message_id, delivery_id, RabbitMqTopology.DELIVERY_EXCHANGE, RabbitMqTopology.DELIVERY_REQUESTED_KEY, command);
        store.replayRequest(app_id, idempotency_key, delivery_id, at);
        return new ReplayReceipt(delivery_id, original.eventId(), source_delivery_id, at);
    }

    @PreAuthorize("@applicationAuthorization.allowed(#app_id)")
    public MonitoringSummary summary(UUID app_id, String api_key) {
        return store.summary(app_id);
    }

    private void validate(String status, String searchQuery, int page, int size, Set<String> states) {
        ListSearch.choices(status, states);
        if (page < 0 || size < 1 || size > 100 || searchQuery.length() > 200)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Invalid filters or pagination (page >= 0, size 1–100)");
    }
}
