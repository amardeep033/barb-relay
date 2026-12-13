package com.barbrelay.delivery.delivery.persistence;

import com.barbrelay.contracts.messaging.DeliveryStates;

import com.barbrelay.delivery.delivery.dto.DeliveryRecord;
import com.barbrelay.delivery.delivery.dto.WebhookResult;
import com.barbrelay.contracts.messaging.DeliveryCommand;
import com.barbrelay.contracts.messaging.DeliveryStatusMessage;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class DeliveryStore {
        private final JdbcTemplate jdbc;
        private final ObjectMapper mapper;

        public DeliveryStore(JdbcTemplate jdbc, ObjectMapper mapper) {
                this.jdbc = jdbc;
                this.mapper = mapper;
        }

        public DeliveryRecord lock(DeliveryCommand incoming) {
                try {
                        jdbc.update(
                                        "INSERT INTO barb_relay_delivery.deliveries (id, event_id, application_id, endpoint_id, command, replay_of_id, created_at, expires_at) VALUES (?, ?, ?, ?, ?::jsonb, ?, ?, ?) ON CONFLICT DO NOTHING",
                                        incoming.deliveryId(),
                                        incoming.eventId(),
                                        incoming.applicationId(),
                                        incoming.endpointId(),
                                        mapper.writeValueAsString(incoming),
                                        incoming.replayOfId(), Timestamp.from(incoming.createdAt()), Timestamp.from(incoming.expiresAt()));
                } catch (JacksonException ex) {
                        throw new IllegalArgumentException("Invalid delivery command", ex);
                }

                // Lock the persisted snapshot even when insertion lost a race with another worker.
                var records = jdbc.query(
                                "SELECT id, command::text, status, attempt_count, status_sequence FROM barb_relay_delivery.deliveries WHERE id = ? FOR UPDATE",
                                (resultSet, rowNumber) -> {
                                        try {
                                                return new DeliveryRecord(
                                                                resultSet.getObject("id", UUID.class),
                                                                mapper.readValue(
                                                                                resultSet.getString("command"),
                                                                                DeliveryCommand.class),
                                                                resultSet.getString("status"),
                                                                resultSet.getInt("attempt_count"),
                                                                resultSet.getLong("status_sequence"));
                                        } catch (JacksonException ex) {
                                                throw new IllegalStateException("Invalid stored delivery", ex);
                                        }
                                },
                                incoming.deliveryId());

                if (records.isEmpty())
                        throw new IllegalArgumentException("Conflicting delivery identity");
                return records.getFirst();
        }

        /** Called while holding the delivery row lock in the short claim transaction. */
        public boolean claim(UUID deliveryId, UUID token, long leaseMs) {
                return jdbc.update("""
                        UPDATE barb_relay_delivery.deliveries
                        SET processing_claim_token=?, processing_claim_until=clock_timestamp() + (? * interval '1 millisecond')
                        WHERE id=? AND NOT is_final
                          AND (processing_claim_until IS NULL OR processing_claim_until <= clock_timestamp())
                        """, token, leaseMs, deliveryId) == 1;
        }

        public boolean ownsClaim(UUID deliveryId, UUID token) {
                return Boolean.TRUE.equals(jdbc.queryForObject("""
                        SELECT EXISTS(SELECT 1 FROM barb_relay_delivery.deliveries
                          WHERE id=? AND processing_claim_token=? AND processing_claim_until > clock_timestamp())
                        """, Boolean.class, deliveryId, token));
        }

        public void releaseClaim(UUID deliveryId, UUID token) {
                jdbc.update("""
                        UPDATE barb_relay_delivery.deliveries
                        SET processing_claim_token=NULL, processing_claim_until=NULL
                        WHERE id=? AND processing_claim_token=?
                        """, deliveryId, token);
        }

        public boolean seen(UUID messageId) {
                return Boolean.TRUE.equals(
                                jdbc.queryForObject(
                                                "SELECT EXISTS(SELECT 1 FROM barb_relay_delivery.delivery_inbox WHERE message_id = ?)",
                                                Boolean.class,
                                                messageId));
        }

        public void processed(UUID messageId, UUID deliveryId) {
                jdbc.update(
                                "INSERT INTO barb_relay_delivery.delivery_inbox(message_id, delivery_id) VALUES (?, ?) ON CONFLICT DO NOTHING",
                                messageId,
                                deliveryId);
        }

        public void result(DeliveryRecord delivery, int attempt, String status, WebhookResult result, Instant nextAttempt) {
                boolean terminal = DeliveryStates.terminal(status);
                Timestamp changedAt = nextStatusTimestamp();
                UUID messageId = UUID.randomUUID();

                jdbc.update(
                                "INSERT INTO barb_relay_delivery.delivery_attempts (delivery_id, attempt_number, http_status, error, started_at, completed_at, response_body, content_type, response_truncated) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                                delivery.id(),
                                attempt,
                                result.httpStatus(),
                                result.error(),
                                Timestamp.from(result.startedAt()),
                                Timestamp.from(result.completedAt()),
                                result.responseBody(),
                                result.contentType(),
                                result.responseTruncated());

                jdbc.update(
                                "UPDATE barb_relay_delivery.deliveries SET status=?,attempt_count=?,status_sequence=?,http_status=?,last_error=?,next_attempt_at=?,updated_at=?,is_final=?,finalized_at=?,completion_message_id=?,status_message_id=? WHERE id=?",
                                status,
                                attempt,
                                delivery.sequence() + 1,
                                result.httpStatus(),
                                result.error(),
                                nextAttempt == null ? null : Timestamp.from(nextAttempt),
                                changedAt,
                                terminal,
                                terminal ? changedAt : null,
                                terminal ? messageId : null,
                                messageId,
                                delivery.id());
        }


        public boolean expired(UUID deliveryId) {
                return Boolean.TRUE.equals(jdbc.queryForObject("SELECT expires_at <= clock_timestamp() FROM barb_relay_delivery.deliveries WHERE id=?", Boolean.class, deliveryId));
        }

        public boolean cancellationRequested(UUID deliveryId) {
                return Boolean.TRUE.equals(jdbc.queryForObject("SELECT cancel_requested FROM barb_relay_delivery.deliveries WHERE id=?", Boolean.class, deliveryId));
        }

        public boolean activeClaim(UUID deliveryId) {
                return Boolean.TRUE.equals(jdbc.queryForObject("SELECT processing_claim_until > clock_timestamp() FROM barb_relay_delivery.deliveries WHERE id=?", Boolean.class, deliveryId));
        }

        public void requestCancellation(UUID deliveryId) {
                jdbc.update("UPDATE barb_relay_delivery.deliveries SET cancel_requested=true WHERE id=? AND NOT is_final", deliveryId);
        }

        public void terminalReason(UUID deliveryId, String reason) {
                jdbc.update("UPDATE barb_relay_delivery.deliveries SET last_error=? WHERE id=?", reason, deliveryId);
        }

        /** Caller holds the row lock and has verified that no live worker owns the delivery. */
        public void finalizeWithoutAttempt(DeliveryRecord delivery, String status, String reason) {
                Timestamp finalized = nextStatusTimestamp();
                UUID messageId = UUID.randomUUID();
                jdbc.update("""
                        UPDATE barb_relay_delivery.deliveries
                        SET status=?,last_error=?,status_sequence=status_sequence+1,is_final=true,
                            finalized_at=?,updated_at=?,completion_message_id=?,status_message_id=?,next_attempt_at=NULL,
                            processing_claim_token=NULL,processing_claim_until=NULL
                        WHERE id=? AND NOT is_final
                        """, status, reason, finalized, finalized, messageId, messageId, delivery.id());
        }

        public List<DeliveryCommand> lifecycleCandidates(int limit) {
                return jdbc.query("""
                        SELECT command::text FROM barb_relay_delivery.deliveries
                        WHERE NOT is_final AND (expires_at <= clock_timestamp() OR cancel_requested)
                          AND (processing_claim_until IS NULL OR processing_claim_until <= clock_timestamp())
                        ORDER BY expires_at,id LIMIT ?
                        """, (row, number) -> mapper.readValue(row.getString(1), DeliveryCommand.class), limit);
        }

        /** Hold the global feed lock through commit so a checkpoint never passes an uncommitted status. */
        private Timestamp nextStatusTimestamp() {
                jdbc.execute("SELECT pg_advisory_xact_lock(7319472051)");
                return jdbc.queryForObject("SELECT greatest(clock_timestamp(),coalesce((SELECT updated_at+interval '1 microsecond' FROM barb_relay_delivery.deliveries WHERE status_sequence>0 ORDER BY updated_at DESC,id DESC LIMIT 1),'epoch'::timestamptz))", Timestamp.class);
        }

        /** Returns the latest committed-attempt snapshot, including its complete history. */
        public DeliveryStatusMessage statusSnapshot(UUID id) {
                return jdbc
                                .query(
                                                "SELECT id,event_id,application_id,endpoint_id,status,attempt_count,status_sequence,http_status,last_error,status_message_id,next_attempt_at,updated_at,(command->>'maxAttempts')::integer AS max_attempts FROM barb_relay_delivery.deliveries WHERE id=? AND status_sequence>0",
                                                (resultSet, rowNumber) -> new DeliveryStatusMessage(
                                                                4,
                                                                resultSet.getObject("status_message_id", UUID.class),
                                                                id,
                                                                resultSet.getObject("event_id", UUID.class),
                                                                resultSet.getObject("application_id", UUID.class),
                                                                resultSet.getObject("endpoint_id", UUID.class),
                                                                resultSet.getString("status"),
                                                                resultSet.getInt("attempt_count"),
                                                                resultSet.getLong("status_sequence"),
                                                                resultSet.getObject("http_status", Integer.class),
                                                                resultSet.getString("last_error"),
                                                                instant(resultSet.getTimestamp("next_attempt_at")),
                                                                resultSet.getTimestamp("updated_at").toInstant(),
                                                                attempts(id), resultSet.getObject("max_attempts", Integer.class)),
                                                id)
                                .stream()
                                .findFirst()
                                .orElseThrow(() -> new IllegalArgumentException("No delivery status snapshot"));
        }

        private List<DeliveryStatusMessage.Attempt> attempts(UUID id) {
                return jdbc.query(
                                "SELECT attempt_number,http_status,error,started_at,completed_at,response_body,content_type,response_truncated FROM barb_relay_delivery.delivery_attempts WHERE delivery_id=? ORDER BY attempt_number",
                                (resultSet, rowNumber) -> new DeliveryStatusMessage.Attempt(
                                                resultSet.getInt("attempt_number"),
                                                resultSet.getObject("http_status", Integer.class),
                                                resultSet.getString("error"),
                                                resultSet.getTimestamp("started_at").toInstant(),
                                                resultSet.getTimestamp("completed_at").toInstant(),
                                                resultSet.getString("response_body"),
                                                resultSet.getString("content_type"),
                                                resultSet.getBoolean("response_truncated")),
                                id);
        }

        private static Instant instant(Timestamp value) {
                return value == null ? null : value.toInstant();
        }

        /** Latest cumulative snapshots in commit-ordered (updated_at, id) order, including pending retries. */
        public List<DeliveryStatusMessage> statusSnapshots(Instant after, UUID afterId, int limit) {
                return jdbc.query("""
                        WITH page AS (
                            SELECT id,event_id,application_id,endpoint_id,status,attempt_count,status_sequence,
                                   http_status,last_error,status_message_id,next_attempt_at,updated_at,(command->>'maxAttempts')::integer AS max_attempts
                            FROM barb_relay_delivery.deliveries
                            WHERE status_sequence>0 AND (updated_at,id)>(?,?)
                            ORDER BY updated_at,id LIMIT ?
                        )
                        SELECT p.*, a.attempt_number, a.http_status AS attempt_http_status,
                               a.error AS attempt_error, a.started_at, a.completed_at,
                               a.response_body, a.content_type, a.response_truncated
                        FROM page p LEFT JOIN barb_relay_delivery.delivery_attempts a ON a.delivery_id=p.id
                        ORDER BY p.updated_at,p.id,a.attempt_number
                        """, resultSet -> {
                        var messages = new ArrayList<DeliveryStatusMessage>();
                        UUID currentId = null;
                        List<DeliveryStatusMessage.Attempt> attempts = null;
                        while (resultSet.next()) {
                                UUID id = resultSet.getObject("id", UUID.class);
                                if (!id.equals(currentId)) {
                                        currentId = id;
                                        attempts = new ArrayList<>();
                                        messages.add(new DeliveryStatusMessage(4,
                                                resultSet.getObject("status_message_id", UUID.class), id,
                                                resultSet.getObject("event_id", UUID.class),
                                                resultSet.getObject("application_id", UUID.class),
                                                resultSet.getObject("endpoint_id", UUID.class), resultSet.getString("status"),
                                                resultSet.getInt("attempt_count"), resultSet.getLong("status_sequence"),
                                                resultSet.getObject("http_status", Integer.class), resultSet.getString("last_error"),
                                                instant(resultSet.getTimestamp("next_attempt_at")), resultSet.getTimestamp("updated_at").toInstant(), attempts,
                                                resultSet.getObject("max_attempts", Integer.class)));
                                }
                                Integer number = resultSet.getObject("attempt_number", Integer.class);
                                if (number != null) {
                                        attempts.add(new DeliveryStatusMessage.Attempt(number,
                                                resultSet.getObject("attempt_http_status", Integer.class),
                                                resultSet.getString("attempt_error"), resultSet.getTimestamp("started_at").toInstant(),
                                                resultSet.getTimestamp("completed_at").toInstant(), resultSet.getString("response_body"),
                                                resultSet.getString("content_type"), resultSet.getBoolean("response_truncated")));
                                }
                        }
                        return messages;
                }, Timestamp.from(after), afterId, limit);
        }

}
