package com.barbrelay.core.monitoring;

import com.barbrelay.contracts.messaging.DeliveryCancellationCommand;
import com.barbrelay.contracts.messaging.DeliveryCommand;
import com.barbrelay.contracts.messaging.DeliveryStates;
import com.barbrelay.contracts.messaging.RabbitMqTopology;
import com.barbrelay.core.auth.access.ResourceAccess;
import com.barbrelay.core.common.security.ApplicationAuthorization;
import com.barbrelay.core.delivery.outbox.Outbox;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;

/** Authorizes and durably queues intent; Delivery remains the sole terminal-state owner. */
@Service
public class DeliveryCancellationService {
    private final ApplicationAuthorization authorization;
    private final ResourceAccess access;
    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;
    private final Outbox outbox;

    public DeliveryCancellationService(ApplicationAuthorization authorization, ResourceAccess access,
            JdbcTemplate jdbc, ObjectMapper mapper, Outbox outbox) {
        this.authorization = authorization;
        this.access = access;
        this.jdbc = jdbc;
        this.mapper = mapper;
        this.outbox = outbox;
    }

    public record Receipt(UUID deliveryId, String status) {}

    @Transactional
    @PreAuthorize("@applicationAuthorization.allowed(#app_id)")
    public List<Receipt> request(UUID app_id, String api_key, List<UUID> deliveryIds) {
        if (deliveryIds == null || deliveryIds.isEmpty() || deliveryIds.size() > 100 || deliveryIds.stream().anyMatch(Objects::isNull))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Select 1–100 deliveries");
        access.lockedApplication(app_id);
        authorization.authorize(app_id, api_key);
        return deliveryIds.stream().distinct().sorted().map(deliveryId -> {
            var states = jdbc.query("SELECT status FROM barb_relay_core.delivery_projections WHERE id=? AND application_id=? FOR UPDATE",
                    (row, number) -> row.getString(1), deliveryId, app_id);
            if (states.isEmpty()) throw ResourceAccess.notFound("Delivery");
            if (DeliveryStates.terminal(states.getFirst())) return new Receipt(deliveryId, states.getFirst());
            var snapshots = jdbc.query("SELECT payload::text FROM barb_relay_core.outbox_messages WHERE aggregate_id=? AND routing_key=? ORDER BY created_at,id LIMIT 1",
                    (row, number) -> mapper.readValue(row.getString(1), DeliveryCommand.class), deliveryId, RabbitMqTopology.DELIVERY_REQUESTED_KEY);
            if (snapshots.isEmpty()) throw new ResponseStatusException(HttpStatus.CONFLICT, "Accepted dispatch snapshot is unavailable");
            var snapshot = snapshots.getFirst();
            snapshot.validate();
            if (!snapshot.deliveryId().equals(deliveryId) || !snapshot.applicationId().equals(app_id))
                throw new IllegalStateException("Conflicting cancellation snapshot");
            UUID messageId = UUID.nameUUIDFromBytes(("barb-relay:cancel:" + deliveryId).getBytes(StandardCharsets.UTF_8));
            var command = new DeliveryCancellationCommand(1, DeliveryCancellationCommand.TYPE, messageId, snapshot);
            command.validate();
            outbox.enqueue(messageId, deliveryId, RabbitMqTopology.DELIVERY_EXCHANGE, RabbitMqTopology.CANCELLATION_KEY, command);
            jdbc.update("UPDATE barb_relay_core.delivery_projections SET cancellation_requested_at=coalesce(cancellation_requested_at,clock_timestamp()) WHERE id=?", deliveryId);
            return new Receipt(deliveryId, "CANCELLATION_REQUESTED");
        }).toList();
    }
}
