package com.barbrelay.core.event;

import com.barbrelay.core.common.telemetry.CommittedLogs;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import com.barbrelay.core.event.dto.EventAccepted;
import com.barbrelay.core.event.dto.EventDetails;
import com.barbrelay.core.event.dto.IngestRequest;

import com.barbrelay.core.common.security.ApplicationAuthorization;
import com.barbrelay.core.auth.access.ResourceAccess;
import com.barbrelay.contracts.messaging.RabbitMqTopology;
import com.barbrelay.contracts.messaging.DeliveryCommand;
import com.barbrelay.core.delivery.outbox.Outbox;
import com.barbrelay.core.delivery.persistence.DeliveryProjectionStore;
import com.barbrelay.core.endpoint.EndpointDeliveryReader;
import com.barbrelay.core.eventtype.EventTypeRepository;
import com.barbrelay.core.ingress.IncomingRequestContext;
import com.barbrelay.core.ingress.IncomingRequestContext.Reason;
import io.opentelemetry.instrumentation.annotations.WithSpan;
import io.opentelemetry.api.trace.Span;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.*;
import tools.jackson.databind.node.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.beans.factory.annotation.Value;
import jakarta.annotation.PostConstruct;
import org.springframework.transaction.annotation.Transactional;
import static com.barbrelay.core.ingress.IncomingRequestContext.*;

@Service
@Transactional
public class EventIngestionService {
    private static final Logger log = LoggerFactory.getLogger(EventIngestionService.class);
    private final IngestionRateLimiter rateLimiter;
    private final ApplicationAuthorization authorization;
    private final ResourceAccess access;
    private final EventTypeRepository types;
    private final EndpointDeliveryReader endpoints;
    private final EventStore store;
    private final DeliveryProjectionStore deliveries;
    private final Outbox outbox;
    @Value("${app.delivery.max-age-seconds:86400}")
    private long deliveryMaxAgeSeconds = 86400;

    @PostConstruct
    void validateDeliveryLifetime() {
        if (deliveryMaxAgeSeconds < 1) throw new IllegalArgumentException("Delivery lifetime must be positive");
    }
    private final ObjectMapper mapper;

    public EventIngestionService(ApplicationAuthorization authorization, ResourceAccess access, EventTypeRepository types,
            EndpointDeliveryReader endpoints, EventStore store, DeliveryProjectionStore deliveries, Outbox outbox,
            ObjectMapper mapper, IngestionRateLimiter rateLimiter) {
        this.rateLimiter = rateLimiter;
        this.authorization = authorization;
        this.access = access;
        this.types = types;
        this.endpoints = endpoints;
        this.store = store;
        this.deliveries = deliveries;
        this.outbox = outbox;
        this.mapper = mapper;
    }

    @PreAuthorize("@applicationAuthorization.allowed(#app_id)")

    // This span measures method execution; its completion does not prove transaction commit.
    @WithSpan("event.accept")
    public EventAccepted receive(UUID app_id, String api_key, String idempotency_key, IngestRequest request) {
        Span.current().setAttribute("barb_relay.application.id", app_id.toString());
        UUID requestId = IncomingRequestContext.id();
        if (requestId != null) Span.current().setAttribute("barb_relay.request.id", requestId.toString());
        rateLimiter.enforce(app_id);
        IncomingRequestContext.eventType(request.eventType());

        if (idempotency_key == null || idempotency_key.isBlank())
            throw reject(HttpStatus.BAD_REQUEST, Reason.IDEMPOTENCY_KEY_MISSING);

        if (idempotency_key.length() > 200)
            throw reject(HttpStatus.BAD_REQUEST, Reason.IDEMPOTENCY_KEY_INVALID);

        if (request.payload() == null || request.payload().isNull())
            throw reject(HttpStatus.BAD_REQUEST, Reason.PAYLOAD_REQUIRED);

        String payload = json(canonical(request.payload()));
        if (payload.getBytes(StandardCharsets.UTF_8).length > 1_000_000)
            throw reject(HttpStatus.CONTENT_TOO_LARGE, Reason.PAYLOAD_TOO_LARGE);

        String hash = hash(request.eventType() + "\n" + payload);
        var application = access.lockedApplication(app_id);
        // Revalidate access under the mutation lock to account for concurrent credential or membership changes.
        authorization.authorize(app_id, api_key);

        var existing = store.existing(app_id, idempotency_key);
        // Return the original receipt only when the same key identifies the same canonical request.
        if (existing.isPresent()) {
            if (!existing.get().requestHash().equals(hash))
                throw reject(HttpStatus.CONFLICT, Reason.IDEMPOTENCY_CONFLICT);
            Span.current().setAttribute("barb_relay.event.id", existing.get().receipt().id().toString());
            duplicate(existing.get().incomingRequestId());
            accepted(existing.get().receipt().id(), Reason.DUPLICATE_ACCEPTED);
            return existing.get().receipt();
        }

        if (!application.isActive())
            throw reject(HttpStatus.CONFLICT, Reason.APPLICATION_INACTIVE);

        var type = types.findByApplicationIdAndName(app_id, request.eventType())
                .orElseThrow(() -> reject(HttpStatus.NOT_FOUND, Reason.EVENT_TYPE_NOT_FOUND));

        if (!type.isActive())
            throw reject(HttpStatus.CONFLICT, Reason.EVENT_TYPE_INACTIVE);

        var targets = endpoints.findSubscribed(app_id, type.getId());
        var inactive = endpoints.findInactiveSubscribed(app_id, type.getId());
        skipped(inactive);
        if (targets.stream().anyMatch(endpoint -> endpoint.signingSecretEncrypted() == null)) {
            throw reject(HttpStatus.CONFLICT, Reason.SIGNING_SECRET_MISSING);
        }

        UUID event_id = UUID.randomUUID();
        Span.current().setAttribute("barb_relay.event.id", event_id.toString());
        Instant at = Instant.now().truncatedTo(ChronoUnit.MICROS);

        // Commit the event, destination projections and dispatch commands in the same transaction.
        store.save(event_id, app_id, type.getId(), type.getName(), idempotency_key, hash, payload, targets.size(), at);
        var body = mapper.createObjectNode().put("id", event_id.toString()).put("type", type.getName()).put("createdAt",
                at.toString());
        body.set("data", canonical(request.payload()));
        String encoded = json(body);

        for (var endpoint : targets) {
            UUID delivery_id = UUID.randomUUID();
            UUID message_id = UUID.randomUUID();

            deliveries.delivery(delivery_id, event_id, app_id, endpoint.id(), endpoint.url(), null, endpoint.maxAttempts());

            var command = new DeliveryCommand(1, message_id, delivery_id, event_id, app_id, endpoint.id(), type.getName(),
                    endpoint.url(), encoded, endpoint.signingSecretEncrypted(), endpoint.signingSecretVersion(),
                    endpoint.rateLimitPerSecond(), endpoint.concurrencyLimit(), endpoint.timeoutMs(),
                    endpoint.maxAttempts(), 1, at).withExpiresAt(at.plusSeconds(deliveryMaxAgeSeconds));
            command.validate();

            outbox.enqueue(message_id, delivery_id, RabbitMqTopology.DELIVERY_EXCHANGE, RabbitMqTopology.DELIVERY_REQUESTED_KEY, command);
        }
        accepted(event_id, !inactive.isEmpty() ? Reason.INACTIVE_ENDPOINTS_SKIPPED
                : targets.isEmpty() ? Reason.NO_SUBSCRIBERS : Reason.ACCEPTED);
        CommittedLogs.afterCommit(() -> log.atInfo()
                .addKeyValue("event", "event.accepted")
                .addKeyValue("event_id", event_id)
                .addKeyValue("application_id", app_id)
                .addKeyValue("request_id", requestId)
                .addKeyValue("deliveries_created", targets.size())
                .log("Event accepted"));
        return new EventAccepted(event_id, type.getName(), targets.size(), at);
    }

    private static String hash(String value) {
        try {
            return HexFormat.of()
                    .formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }

    // Ignore object-key ordering when comparing idempotent submissions; array order remains significant.
    private static JsonNode canonical(JsonNode value) {
        if (value.isObject()) {
            ObjectNode result = JsonNodeFactory.instance.objectNode();
            var names = new ArrayList<String>();
            value.propertyNames().forEach(names::add);
            names.sort(String::compareTo);
            names.forEach(name -> result.set(name, canonical(value.get(name))));
            return result;
        }
        if (value.isArray()) {
            ArrayNode result = JsonNodeFactory.instance.arrayNode();
            value.forEach(item -> result.add(canonical(item)));
            return result;
        }
        return value;
    }

    private String json(JsonNode value) {
        try {
            return mapper.writeValueAsString(value);
        } catch (JacksonException ex) {
            throw new IllegalStateException("Cannot encode event", ex);
        }
    }

    @Transactional(readOnly = true)
    @PreAuthorize("@applicationAuthorization.allowed(#app_id)")
    public EventDetails details(UUID app_id, UUID event_id, String api_key, boolean include_deliveries) {
        return store.details(app_id, event_id, include_deliveries).orElseThrow(() -> ResourceAccess.notFound("Event"));
    }

}
