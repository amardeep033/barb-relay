package com.barbrelay.core.event;

import com.barbrelay.contracts.messaging.DeliveryStates;

import com.barbrelay.core.event.dto.EventAccepted;
import com.barbrelay.core.event.dto.EventDeliveryView;
import com.barbrelay.core.event.dto.EventDetails;

import com.barbrelay.core.ingress.IncomingRequestContext;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class EventStore {
    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;

    public EventStore(JdbcTemplate jdbc, ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.mapper = mapper;
    }

    public Optional<Stored> existing(UUID app_id, String idempotency_key) {
        return jdbc.query(
                "SELECT id,event_type,delivery_count,created_at,request_hash,incoming_request_id FROM barb_relay_core.received_events WHERE application_id=? AND idempotency_key=?",
                (resultSet, rowNumber) -> {
                    var receipt = new EventAccepted(resultSet.getObject("id", UUID.class), resultSet.getString("event_type"),
                            resultSet.getInt("delivery_count"), resultSet.getTimestamp("created_at").toInstant());
                    return new Stored(resultSet.getString("request_hash"), receipt,
                            resultSet.getObject("incoming_request_id", UUID.class));
                }, app_id, idempotency_key).stream().findFirst();
    }

    public record Stored(String requestHash, EventAccepted receipt, UUID incomingRequestId) {
        public Stored(String hash, EventAccepted receipt) {
            this(hash, receipt, null);
        }
    }

    public void save(UUID event_id, UUID app_id, UUID type_id, String type, String idempotency_key, String hash, String payload, int count,
            Instant at) {
        jdbc.update(
                """
                        INSERT INTO barb_relay_core.received_events
                            (id, application_id, event_type_id, event_type, idempotency_key, request_hash, payload, delivery_count, created_at, incoming_request_id)
                        VALUES (?, ?, ?, ?, ?, ?, ?::jsonb, ?, ?, ?)
                        """,
                event_id, app_id, type_id, type, idempotency_key, hash, payload, count, Timestamp.from(at), IncomingRequestContext.id());
        jdbc.update(
                "UPDATE barb_relay_core.incoming_requests SET outcome='ACCEPTED',http_status=202,reason_code='ACCEPTED',reason='Event accepted',event_type=? WHERE id=?",
                type, IncomingRequestContext.id());
    }

    public Optional<EventDetails> details(UUID app_id, UUID event_id, boolean include_deliveries) {
        var rows = jdbc.query(
                "SELECT id, event_type, payload::text, created_at, incoming_request_id FROM barb_relay_core.received_events WHERE application_id = ? AND id = ?",
                (resultSet, rowNumber) -> {
                    try {
                        return new EventDetails(event_id, app_id, resultSet.getString("event_type"),
                                mapper.readTree(resultSet.getString("payload")), resultSet.getTimestamp("created_at").toInstant(),
                                DeliveryStates.PENDING, List.of(), resultSet.getObject("incoming_request_id", UUID.class));
                    } catch (JacksonException ex) {
                        throw new IllegalStateException("Stored event is invalid", ex);
                    }
                }, app_id, event_id);
        if (rows.isEmpty())
            return Optional.empty();
        List<EventDeliveryView> deliveries = include_deliveries ? jdbc.query(
                "SELECT d.id, d.endpoint_id, d.status, d.attempt_count, d.http_status, d.last_error, d.updated_at, coalesce(d.endpoint_url, ep.url) endpoint_url, d.replay_of_id, child.id replay_id FROM barb_relay_core.delivery_projections d LEFT JOIN barb_relay_core.endpoints ep ON ep.id = d.endpoint_id LEFT JOIN barb_relay_core.delivery_projections child ON child.replay_of_id = d.id WHERE d.event_id = ? ORDER BY d.created_at, d.id",
                (resultSet, rowNumber) -> new EventDeliveryView(resultSet.getObject("id", UUID.class),
                        resultSet.getObject("endpoint_id", UUID.class),
                        resultSet.getString("status"), resultSet.getInt("attempt_count"), resultSet.getObject("http_status", Integer.class),
                        resultSet.getString("last_error"),
                        resultSet.getTimestamp("updated_at").toInstant(), resultSet.getString("endpoint_url"),
                        resultSet.getObject("replay_of_id", UUID.class), resultSet.getObject("replay_id", UUID.class)),
                event_id) : List.of();
        String status = jdbc.queryForObject("""
                SELECT CASE WHEN count(*)=0 THEN 'NO_SUBSCRIBERS'
                    WHEN count(*) FILTER(WHERE d.status IN ('PENDING','RETRY_SCHEDULED'))>0 THEN 'PENDING'
                    WHEN count(*) FILTER(WHERE d.status IN ('DEAD','CANCELLED'))>0 THEN 'FAILED'
                    ELSE 'SUCCEEDED' END
                FROM barb_relay_core.delivery_projections d WHERE d.event_id=?
                  AND NOT EXISTS(SELECT 1 FROM barb_relay_core.delivery_projections child WHERE child.replay_of_id=d.id)
                """, String.class, event_id);
        var event = rows.getFirst();
        return Optional.of(new EventDetails(event_id, app_id, event.eventType(), event.payload(), event.createdAt(), status,
                deliveries, event.incomingRequestId()));
    }

}
