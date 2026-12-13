package com.barbrelay.core.endpoint;

import java.util.List;
import java.util.Set;
import com.barbrelay.core.auth.access.ResourceAccess;
import com.barbrelay.core.common.crypto.SecretEncryption;
import com.barbrelay.core.eventtype.EventTypeRepository;
import com.barbrelay.core.workspace.AuditLogs;
import com.barbrelay.core.workspace.ClientService;
import com.barbrelay.core.workspace.dto.ClientUser;
import com.barbrelay.core.auth.access.WorkspaceAccess;
import com.barbrelay.core.user.UserAccountRepository;
import com.barbrelay.core.delivery.persistence.DeliveryProjectionStore;
import com.barbrelay.contracts.messaging.DeliveryStatusMessage;
import jakarta.persistence.EntityManager;
import java.util.UUID;
import java.time.Instant;
import java.sql.Timestamp;
import com.barbrelay.core.monitoring.MonitoringStore;
import tools.jackson.databind.ObjectMapper;
import org.hibernate.SessionFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.server.ResponseStatusException;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@Tag("integration")
@EnabledIfEnvironmentVariable(named = "RELAY_DB_TEST", matches = "true")
@DataJpaTest(properties = {"spring.datasource.url=${RELAY_DB_URL}", "spring.datasource.username=${RELAY_DB_USER}", "spring.datasource.password=${RELAY_DB_PASSWORD:}", "spring.sql.init.mode=always", "spring.jpa.properties.hibernate.generate_statistics=true"})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class EndpointPageDatabaseTest {
    @Autowired EndpointRepository endpoints;
    @Autowired EventTypeRepository eventTypes;
    @Autowired JdbcTemplate db;
    @Autowired EntityManager entityManager;
    @Autowired UserAccountRepository users;

    @Test
    void paginatedEndpointsLoadSubscriptionsInOneAdditionalQuery() {
        UUID client = UUID.randomUUID(), user = UUID.randomUUID(), app = UUID.randomUUID(), type = UUID.randomUUID();
        db.update("INSERT INTO barb_relay_core.clients(id,name) VALUES (?,?)", client, "Company");
        db.update("INSERT INTO barb_relay_core.users(id,client_id,name,email,password_hash) VALUES (?,?,?,?,?)", user, client, "Person", user + "@example.com", "hash");
        db.update("INSERT INTO barb_relay_core.applications(id,client_id,user_id,name) VALUES (?,?,?,?)", app, client, user, "App");
        db.update("INSERT INTO barb_relay_core.event_types(id,application_id,name) VALUES (?,?,?)", type, app, "order.created");
        for (int endpointIndex = 0; endpointIndex < 4; endpointIndex++) {
            UUID endpoint = UUID.randomUUID();
            db.update("INSERT INTO barb_relay_core.endpoints(id,application_id,url,name) VALUES (?,?,?,?)", endpoint, app, "https://example.com/" + endpointIndex, "endpoint-" + endpointIndex);
            if (endpointIndex != 1) db.update("INSERT INTO barb_relay_core.endpoint_event_types(endpoint_id,event_type_id) VALUES (?,?)", endpoint, type);
        }
        entityManager.clear();
        var stats = entityManager.getEntityManagerFactory().unwrap(SessionFactory.class).getStatistics();
        stats.clear();
        var service = new EndpointService(endpoints, eventTypes, mock(ResourceAccess.class), mock(SecretEncryption.class), mock(AuditLogs.class), false);
        var page = service.listEndpoints(app, "", "", PageRequest.of(0, 2, Sort.by("name")));
        assertEquals(4, page.totalElements());
        assertEquals(List.of("endpoint-0", "endpoint-1"), page.items().stream().map(endpoint -> endpoint.name()).toList());
        assertEquals(List.of(type), page.items().get(0).eventTypeIds());
        assertTrue(page.items().get(1).eventTypeIds().isEmpty());
        assertTrue(stats.getPrepareStatementCount() <= 3, "endpoint page, count, and subscription fetch should use at most three queries");
    }

    @Test
    void userMappingsAcceptCompanyAppsAndRejectOtherCompanies() {
        UUID client = UUID.randomUUID(), other = UUID.randomUUID(), owner = UUID.randomUUID();
        UUID first = UUID.randomUUID(), second = UUID.randomUUID(), foreign = UUID.randomUUID();
        db.update("INSERT INTO barb_relay_core.clients(id,name) VALUES (?,?),(?,?)", client, "Company", other, "Other");
        db.update("INSERT INTO barb_relay_core.users(id,client_id,name,email,password_hash) VALUES (?,?,?,?,?)", owner, client, "Owner", owner + "@example.com", "hash");
        db.update("INSERT INTO barb_relay_core.applications(id,client_id,user_id,name) VALUES (?,?,?,?),(?,?,?,?),(?,?,?,?)",
                first, client, owner, "First", second, client, owner, "Second", foreign, other, owner, "Foreign");
        var encoder = mock(PasswordEncoder.class);
        when(encoder.encode(anyString())).thenReturn("hash");
        var service = new ClientService(db, mock(WorkspaceAccess.class), mock(AuditLogs.class), users, encoder);
        var created = service.createUser(client, new ClientUser("User", UUID.randomUUID() + "@example.com", "password12345", "USER", Set.of(first, second)));
        assertEquals(2L, db.queryForObject("SELECT count(*) FROM barb_relay_core.workspace_members WHERE user_id=?", Long.class, created.id()));
        var error = assertThrows(ResponseStatusException.class, () -> service.createUser(client,
                new ClientUser("User", UUID.randomUUID() + "@example.com", "password12345", "USER", Set.of(first, foreign))));
        assertEquals(400, error.getStatusCode().value());
    }

    @Test
    void completionAttemptsAreBatchInsertedAndDeduplicated() {
        UUID client = UUID.randomUUID(), user = UUID.randomUUID(), app = UUID.randomUUID();
        UUID type = UUID.randomUUID(), endpoint = UUID.randomUUID(), incoming = UUID.randomUUID();
        UUID event = UUID.randomUUID(), delivery = UUID.randomUUID();
        db.update("INSERT INTO barb_relay_core.clients(id,name) VALUES (?,?)", client, "Company");
        db.update("INSERT INTO barb_relay_core.users(id,client_id,name,email,password_hash) VALUES (?,?,?,?,?)", user, client, "Person", user + "@example.com", "hash");
        db.update("INSERT INTO barb_relay_core.applications(id,client_id,user_id,name) VALUES (?,?,?,?)", app, client, user, "App");
        db.update("INSERT INTO barb_relay_core.event_types(id,application_id,name) VALUES (?,?,?)", type, app, "order.created");
        db.update("INSERT INTO barb_relay_core.endpoints(id,application_id,url) VALUES (?,?,?)", endpoint, app, "https://example.com/hook");
        db.update("INSERT INTO barb_relay_core.incoming_requests(id,requested_application_id,received_at,duration_ms,http_status,outcome,reason_code,reason,auth_method,idempotency_key_present,client_ip) VALUES (?,?,now(),0,202,'ACCEPTED','ACCEPTED','accepted','NONE',true,'127.0.0.1')", incoming, app.toString());
        db.update("INSERT INTO barb_relay_core.received_events(id,application_id,event_type_id,event_type,idempotency_key,request_hash,payload,delivery_count,created_at,incoming_request_id) VALUES (?,?,?,?,?,?,'{}'::jsonb,1,now(),?)", event, app, type, "order.created", "key", "hash", incoming);
        db.update("INSERT INTO barb_relay_core.delivery_projections(id,event_id,application_id,endpoint_id) VALUES (?,?,?,?)", delivery, event, app, endpoint);
        Instant at = Instant.now();
        var attempts = List.of(new DeliveryStatusMessage.Attempt(1, 503, "unavailable", at, at, null, null, false),
                new DeliveryStatusMessage.Attempt(2, 200, null, at, at, null, null, false));
        var message = new DeliveryStatusMessage(2, UUID.randomUUID(), delivery, event, app, endpoint, "SUCCEEDED", 2, 2, 200, null, null, at, attempts);
        var store = new DeliveryProjectionStore(db);
        store.applyStatus(message);
        store.applyStatus(message);
        assertEquals(2L, db.queryForObject("SELECT count(*) FROM barb_relay_core.delivery_attempt_projections WHERE delivery_id=?", Long.class, delivery));
        assertEquals("SUCCEEDED", db.queryForObject("SELECT status FROM barb_relay_core.delivery_projections WHERE id=?", String.class, delivery));
    }

    @Test
    void retrySnapshotsRepairGapsIgnoreStaleMessagesAndKeepTerminalStateImmutable() {
        UUID client = UUID.randomUUID(), user = UUID.randomUUID(), app = UUID.randomUUID();
        UUID type = UUID.randomUUID(), endpoint = UUID.randomUUID(), incoming = UUID.randomUUID();
        UUID event = UUID.randomUUID(), delivery = UUID.randomUUID();
        db.update("INSERT INTO barb_relay_core.clients(id,name) VALUES (?,?)", client, "Company");
        db.update("INSERT INTO barb_relay_core.users(id,client_id,name,email,password_hash) VALUES (?,?,?,?,?)", user, client, "Person", user + "@example.com", "hash");
        db.update("INSERT INTO barb_relay_core.applications(id,client_id,user_id,name) VALUES (?,?,?,?)", app, client, user, "App");
        db.update("INSERT INTO barb_relay_core.event_types(id,application_id,name) VALUES (?,?,?)", type, app, "order.created");
        db.update("INSERT INTO barb_relay_core.endpoints(id,application_id,url) VALUES (?,?,?)", endpoint, app, "https://example.com/hook");
        db.update("INSERT INTO barb_relay_core.incoming_requests(id,requested_application_id,received_at,duration_ms,http_status,outcome,reason_code,reason,auth_method,idempotency_key_present,client_ip) VALUES (?,?,now(),0,202,'ACCEPTED','ACCEPTED','accepted','NONE',true,'127.0.0.1')", incoming, app.toString());
        db.update("INSERT INTO barb_relay_core.received_events(id,application_id,event_type_id,event_type,idempotency_key,request_hash,payload,delivery_count,created_at,incoming_request_id) VALUES (?,?,?,?,?,?,'{}'::jsonb,1,now(),?)", event, app, type, "order.created", "key", "hash", incoming);
        db.update("INSERT INTO barb_relay_core.delivery_projections(id,event_id,application_id,endpoint_id) VALUES (?,?,?,?)", delivery, event, app, endpoint);
        var store = new DeliveryProjectionStore(db);
        Instant at = Instant.now();
        var first = new DeliveryStatusMessage.Attempt(1, 503, "HTTP 503", at, at, null, null, false);
        var second = new DeliveryStatusMessage.Attempt(2, null, "Network failure", at, at, null, null, false);
        var third = new DeliveryStatusMessage.Attempt(3, 200, null, at, at, null, null, false);
        // Attempt two arrives first: its cumulative history repairs the missing first update.
        var retry = new DeliveryStatusMessage(4, UUID.randomUUID(), delivery, event, app, endpoint,
                "RETRY_SCHEDULED", 2, 2, null, "Network failure", at.plusSeconds(30), at, List.of(first, second), 5);
        store.applyStatus(retry);
        store.applyStatus(retry);
        assertEquals("RETRY_SCHEDULED", db.queryForObject("SELECT status FROM barb_relay_core.delivery_projections WHERE id=?", String.class, delivery));
        assertEquals(2, db.queryForObject("SELECT attempt_count FROM barb_relay_core.delivery_projections WHERE id=?", Integer.class, delivery));
        assertNotNull(db.queryForObject("SELECT next_attempt_at FROM barb_relay_core.delivery_projections WHERE id=?", Timestamp.class, delivery));
        assertEquals(2L, db.queryForObject("SELECT count(*) FROM barb_relay_core.delivery_attempt_projections WHERE delivery_id=?", Long.class, delivery));
        var ongoing = new MonitoringStore(db, new ObjectMapper());
        assertEquals(1, ongoing.summary(app).pending());
        assertEquals("PENDING", ongoing.events(app, "", "", 0, 20).items().getFirst().status());
        assertEquals(2, ongoing.delivery(app, delivery).orElseThrow().attemptCount());
        var stale = new DeliveryStatusMessage(4, UUID.randomUUID(), delivery, event, app, endpoint,
                "RETRY_SCHEDULED", 1, 1, 503, "HTTP 503", at.plusSeconds(30), at, List.of(first), 5);
        store.applyStatus(stale);
        assertEquals(2, db.queryForObject("SELECT attempt_count FROM barb_relay_core.delivery_projections WHERE id=?", Integer.class, delivery));
        var terminal = new DeliveryStatusMessage(4, UUID.randomUUID(), delivery, event, app, endpoint,
                "SUCCEEDED", 3, 3, 200, null, null, at, List.of(first, second, third), 5);
        store.applyStatus(terminal);
        store.applyStatus(stale);
        var conflicting = new DeliveryStatusMessage(4, UUID.randomUUID(), delivery, event, app, endpoint,
                "DEAD", 2, 100, null, "Network failure", null, at, List.of(first, second), 5);
        store.applyStatus(conflicting);
        assertEquals("SUCCEEDED", db.queryForObject("SELECT status FROM barb_relay_core.delivery_projections WHERE id=?", String.class, delivery));
        assertEquals(3L, db.queryForObject("SELECT count(*) FROM barb_relay_core.delivery_attempt_projections WHERE delivery_id=?", Long.class, delivery));
        assertNull(db.queryForObject("SELECT next_attempt_at FROM barb_relay_core.delivery_projections WHERE id=?", Timestamp.class, delivery));
        var monitoring = new MonitoringStore(db, new ObjectMapper());
        var view = monitoring.delivery(app, delivery).orElseThrow();
        assertEquals(5, view.maxAttempts());
        assertEquals(3, view.attemptCount());
        assertEquals("SUCCEEDED", monitoring.events(app, "", "", 0, 20).items().getFirst().status());
    }
}
