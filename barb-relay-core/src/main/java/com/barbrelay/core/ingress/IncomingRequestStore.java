package com.barbrelay.core.ingress;

import com.barbrelay.core.common.DomainValues;
import com.barbrelay.core.common.dto.PageResult;
import com.barbrelay.core.ingress.dto.IncomingRequestEntry;
import com.barbrelay.core.common.search.ListSearch;
import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Timestamp;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@Repository
public class IncomingRequestStore {
    private final JdbcTemplate db;
    private final ObjectMapper mapper;

    public IncomingRequestStore(JdbcTemplate db, ObjectMapper mapper) {
        this.db = db;
        this.mapper = mapper;
    }

    // Commit request history independently so a business-transaction rollback cannot erase it.
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void begin(IncomingRequestEntry entry, String presented_key) {
        UUID requested_app_id = null;
        try {
            requested_app_id = UUID.fromString(entry.requestedApplicationId());
        } catch (IllegalArgumentException ignored) {
        }
        UUID key_id = null;
        String key_name = null;
        if (requested_app_id != null && presented_key != null && presented_key.matches("er_[A-Za-z0-9_-]{43}")) {
            String hash;
            try {
                hash = HexFormat.of().formatHex(
                        MessageDigest.getInstance("SHA-256").digest(presented_key.getBytes(StandardCharsets.UTF_8)));
            } catch (NoSuchAlgorithmException impossible) {
                throw new IllegalStateException(impossible);
            }

            var keys = db.queryForList("SELECT id,name FROM barb_relay_core.api_keys WHERE application_id=? AND key_hash=?",
                    requested_app_id, hash);
            if (!keys.isEmpty()) {
                key_id = (UUID) keys.getFirst().get("id");
                key_name = (String) keys.getFirst().get("name");
            }
        }
        db.update(
                """
                        INSERT INTO barb_relay_core.incoming_requests
                        (id,application_id,requested_application_id,received_at,duration_ms,http_status,outcome,reason_code,reason,auth_method,idempotency_key_present,client_ip,api_key_id,api_key_name)
                        VALUES (?,(SELECT id FROM barb_relay_core.applications WHERE id=?),?,?,0,102,'PROCESSING','PROCESSING','Request is being processed',?,?,?,?,?)
                        """,
                entry.id(), requested_app_id, entry.requestedApplicationId(), Timestamp.from(entry.receivedAt()),
                entry.authMethod(), entry.idempotencyKeyPresent(), entry.clientIp(), key_id, key_name);
    }

    // Commit request history independently so a business-transaction rollback cannot erase it.
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void append(IncomingRequestEntry entry) {
        try {
            db.update(
                    """
                            UPDATE barb_relay_core.incoming_requests SET duration_ms=?,http_status=?,outcome=?,reason_code=?,reason=?,event_type=?,skipped_endpoints=?::jsonb,duplicate_of_id=? WHERE id=?
                            """,
                    entry.durationMs(), entry.httpStatus(), entry.outcome(), entry.reasonCode(), entry.reason(),
                    entry.eventType(), mapper.writeValueAsString(entry.skippedEndpoints()), entry.duplicateOfId(),
                    entry.id());
        } catch (JacksonException invalid) {
            throw new IllegalStateException("Unable to encode endpoint audit IDs");
        }
    }

    private static final String FROM = " FROM barb_relay_core.incoming_requests r LEFT JOIN barb_relay_core.received_events e ON e.incoming_request_id=coalesce(r.duplicate_of_id,r.id)";

    @Transactional(readOnly = true)
    public PageResult<IncomingRequestEntry> list(UUID app_id, String outcome, String searchQuery, String api_key_name,
            String auth_method, Integer http_status, int page, int size) {
        var outcomes = ListSearch.choices(outcome, Set.of(DomainValues.PROCESSING, DomainValues.ACCEPTED, DomainValues.REJECTED, DomainValues.ERROR));
        var credentials = ListSearch.choices(auth_method, Set.of(DomainValues.API_KEY, DomainValues.DASHBOARD, DomainValues.NONE));
        if (page < 0 || size < 1 || size > 100 || searchQuery.length() > 200 || api_key_name.length() > 120
                || (http_status != null && (http_status < 100 || http_status > 599)))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid request-history filters or pagination");
        String where = " WHERE true";
        List<Object> args = new ArrayList<>();
        if (app_id != null) {
            where += " AND r.application_id=?";
            args.add(app_id);
        }
        if (!outcomes.isEmpty()) {
            where += " AND r.outcome IN (" + String.join(",", Collections.nCopies(outcomes.size(), "?")) + ")";
            args.addAll(outcomes);
        }
        if (!api_key_name.isBlank()) {
            where += " AND strpos(lower(coalesce(r.api_key_name,'')),lower(?))>0";
            args.add(api_key_name);
        }
        if (!credentials.isEmpty()) {
            where += " AND r.auth_method IN (" + String.join(",", Collections.nCopies(credentials.size(), "?")) + ")";
            args.addAll(credentials);
        }
        if (http_status != null) {
            where += " AND r.http_status=?";
            args.add(http_status);
        }
        if (!searchQuery.isBlank()) {
            where += " AND (strpos(lower(r.id::text),lower(?))>0 OR strpos(lower(coalesce(r.event_type,'')),lower(?))>0 OR strpos(lower(r.reason_code),lower(?))>0 OR strpos(lower(r.reason),lower(?))>0 OR strpos(lower(r.requested_application_id),lower(?))>0 OR strpos(r.http_status::text,?)>0 OR strpos(lower(coalesce(r.api_key_name,'')),lower(?))>0 OR strpos(lower(coalesce(e.id::text,'')),lower(?))>0 OR strpos(lower(r.auth_method),lower(?))>0 OR strpos(lower(r.client_ip),lower(?))>0)";
            for (int searchFieldIndex = 0; searchFieldIndex < 10; searchFieldIndex++)
                args.add(searchQuery);
        }
        long total = db.queryForObject("SELECT count(*)" + FROM + where, Long.class, args.toArray());
        args.add(size);
        args.add((long) page * size);
        var rows = db.query("SELECT r.*,CASE WHEN r.outcome='ACCEPTED' THEN e.id END AS event_id" + FROM + where
                + " ORDER BY r.received_at DESC,r.id DESC LIMIT ? OFFSET ?", (resultSet, rowNumber) -> {
                    try {
                        return new IncomingRequestEntry(resultSet.getObject("id", UUID.class),
                                resultSet.getObject("application_id", UUID.class), resultSet.getString("requested_application_id"),
                                resultSet.getTimestamp("received_at").toInstant(), resultSet.getLong("duration_ms"),
                                resultSet.getInt("http_status"), resultSet.getString("outcome"),
                                resultSet.getString("reason_code"), resultSet.getString("reason"),
                                resultSet.getObject("event_id", UUID.class), resultSet.getString("event_type"),
                                resultSet.getString("auth_method"), resultSet.getBoolean("idempotency_key_present"),
                                resultSet.getString("client_ip"),
                                mapper.readValue(resultSet.getString("skipped_endpoints"), new TypeReference<List<UUID>>() {
                                }), resultSet.getObject("api_key_id", UUID.class), resultSet.getString("api_key_name"),
                                resultSet.getObject("duplicate_of_id", UUID.class));
                    } catch (JacksonException invalid) {
                        throw new IllegalStateException("Invalid endpoint audit IDs");
                    }
                }, args.toArray());
        return new PageResult<>(rows, page, size, total, (int) ((total + size - 1) / size));
    }
}
