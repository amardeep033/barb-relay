package com.barbrelay.core.delivery.persistence;

import com.barbrelay.contracts.messaging.DeliveryStates;
import com.barbrelay.core.common.telemetry.CommittedLogs;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import com.barbrelay.contracts.messaging.DeliveryStatusMessage;
import java.sql.Timestamp;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Applies status identity, attempt history and projection state within the caller transaction. */
@Repository
@Transactional(propagation = Propagation.MANDATORY)
public class DeliveryProjectionStore {
    private static final Logger log = LoggerFactory.getLogger(DeliveryProjectionStore.class);
    private final JdbcTemplate jdbc;

    public DeliveryProjectionStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void delivery(UUID delivery_id, UUID event_id, UUID app_id, UUID endpoint_id, String url) {
        delivery(delivery_id, event_id, app_id, endpoint_id, url, null);
    }

    public void delivery(UUID delivery_id, UUID event_id, UUID app_id, UUID endpoint_id, String url,
            UUID replay_of_id) {
        delivery(delivery_id, event_id, app_id, endpoint_id, url, replay_of_id, null);
    }

    public void delivery(UUID delivery_id, UUID event_id, UUID app_id, UUID endpoint_id, String url,
            UUID replay_of_id, Integer maxAttempts) {
        jdbc.update(
                "INSERT INTO barb_relay_core.delivery_projections (id, event_id, application_id, endpoint_id, endpoint_url, replay_of_id, max_attempts) VALUES (?, ?, ?, ?, ?, ?, ?)",
                delivery_id, event_id, app_id, endpoint_id, url, replay_of_id, maxAttempts);
    }

    private record Projection(long sequence, String status) {
    }

    public void applyStatus(DeliveryStatusMessage message) {
        message.validate();

        // Serialize broker status and reconciliation updates for the same delivery.
        var rows = jdbc.query(
                "SELECT last_sequence,status FROM barb_relay_core.delivery_projections WHERE id = ? AND event_id = ? AND application_id = ? AND endpoint_id = ? FOR UPDATE",
                (resultSet, rowNumber) -> new Projection(resultSet.getLong(1), resultSet.getString(2)), message.deliveryId(), message.eventId(),
                message.applicationId(), message.endpointId());
        if (rows.isEmpty())
            throw new IllegalArgumentException("Unknown delivery status target");

        // Record handled message IDs even when stale or conflicting status is later ignored.
        int inserted = jdbc.update(
                "INSERT INTO barb_relay_core.status_inbox(message_id, delivery_id) VALUES (?, ?) ON CONFLICT DO NOTHING",
                message.messageId(), message.deliveryId());
        if (inserted == 0)
            return;

        var current = rows.getFirst();
        // A terminal outcome cannot be replaced by a conflicting completion.
        if (DeliveryStates.terminal(current.status()) && !current.status().equals(message.status()))
            return;

        // Backfill missing attempts before ignoring an equivalent terminal snapshot.
        var attempt_rows = new ArrayList<Object[]>();
        for (var attempt : message.attempts()) {
            attempt_rows.add(new Object[] { message.deliveryId(), attempt.attemptNumber(), attempt.httpStatus(),
                    attempt.error(), Timestamp.from(attempt.startedAt()), Timestamp.from(attempt.completedAt()),
                    attempt.responseBody(), attempt.contentType(), attempt.responseTruncated() });
        }
        if (!attempt_rows.isEmpty()) {
            jdbc.batchUpdate(
                    "INSERT INTO barb_relay_core.delivery_attempt_projections (delivery_id, attempt_number, http_status, error, started_at, completed_at, response_body, content_type, response_truncated) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?) ON CONFLICT DO NOTHING",
                    attempt_rows);
        }

        // Only advancing sequences may update nonterminal projections.
        if (message.sequence() <= current.sequence() || DeliveryStates.terminal(current.status()))
            return;

        jdbc.update("""
                UPDATE barb_relay_core.delivery_projections SET status = ?, attempt_count = ?, last_sequence = ?,
                    http_status = ?, last_error = ?, updated_at = ?, next_attempt_at = ?,
                    max_attempts = coalesce(?, max_attempts) WHERE id = ?
                """, message.status(), message.attemptCount(), message.sequence(), message.httpStatus(),
                message.error(),
                Timestamp.from(message.updatedAt()), message.nextAttemptAt() == null ? null : Timestamp.from(message.nextAttemptAt()),
                message.maxAttempts(), message.deliveryId());
        if (DeliveryStates.terminal(message.status())) {
            CommittedLogs.afterCommit(() -> log.atInfo()
                    .addKeyValue("event", "delivery.completed")
                    .addKeyValue("event_id", message.eventId())
                    .addKeyValue("delivery_id", message.deliveryId())
                    .addKeyValue("application_id", message.applicationId())
                    .addKeyValue("endpoint_id", message.endpointId())
                    .addKeyValue("status", message.status())
                    .addKeyValue("attempt_count", message.attemptCount())
                    .log("Delivery projection completed"));
        }
    }
}
