package com.barbrelay.core.delivery.reconciliation;

import com.barbrelay.contracts.messaging.DeliveryStatusMessage;
import com.barbrelay.core.delivery.client.DeliveryCompletionClient;
import com.barbrelay.core.delivery.messaging.StatusUpdateService;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.sql.Timestamp;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Verifies checkpoint races and transaction boundaries with independent PostgreSQL connections. */
@Tag("integration")
@EnabledIfEnvironmentVariable(named = "RELAY_DB_TEST", matches = "true")
class ReconciliationDatabaseTest {
    private DriverManagerDataSource dataSource;
    private JdbcTemplate jdbc;
    private DeliveryCompletionClient client;
    private StatusUpdateService updates;
    private ReconciliationService service;

    @BeforeEach void setup() {
        dataSource = new DriverManagerDataSource(System.getenv("RELAY_DB_URL"), System.getenv("RELAY_DB_USER"),
                System.getenv().getOrDefault("RELAY_DB_PASSWORD", ""));
        jdbc = new JdbcTemplate(dataSource);
        jdbc.execute("CREATE SCHEMA IF NOT EXISTS barb_relay_core");
        jdbc.execute("CREATE TABLE IF NOT EXISTS barb_relay_core.reconciliation_cursors(name varchar(80) PRIMARY KEY, finalized_at timestamptz NOT NULL, delivery_id uuid NOT NULL, updated_at timestamptz NOT NULL DEFAULT now())");
        jdbc.update("INSERT INTO barb_relay_core.reconciliation_cursors(name,finalized_at,delivery_id) VALUES ('barb-relay-delivery-status','epoch','00000000-0000-0000-0000-000000000000') ON CONFLICT(name) DO UPDATE SET finalized_at='epoch',delivery_id=EXCLUDED.delivery_id");
        jdbc.execute("CREATE TABLE IF NOT EXISTS barb_relay_core.reconciliation_test_applied(message_id uuid PRIMARY KEY)");
        jdbc.execute("TRUNCATE barb_relay_core.reconciliation_test_applied");
        client = mock(DeliveryCompletionClient.class);
        updates = mock(StatusUpdateService.class);
        doAnswer(invocation -> {
            assertTrue(TransactionSynchronizationManager.isActualTransactionActive());
            DeliveryStatusMessage message = invocation.getArgument(0);
            jdbc.update("INSERT INTO barb_relay_core.reconciliation_test_applied VALUES (?)", message.messageId());
            return null;
        }).when(updates).apply(any());
        var manager = new DataSourceTransactionManager(dataSource);
        var target = new ReconciliationService(jdbc, client, updates, 2, manager);
        var interceptor = new TransactionInterceptor();
        interceptor.setTransactionManager(manager);
        interceptor.setTransactionAttributeSource(new AnnotationTransactionAttributeSource());
        var proxy = new ProxyFactory(target);
        proxy.addAdvice(interceptor);
        service = (ReconciliationService) proxy.getProxy();
    }

    @Test void lifecycleSchemaUpgradeSupportsExistingCoreTables() {
        // The minimal reconciliation fixture must have the production bootstrap defaults.
        jdbc.execute("ALTER TABLE barb_relay_core.reconciliation_cursors ALTER COLUMN finalized_at SET DEFAULT 'epoch'::timestamptz, ALTER COLUMN delivery_id SET DEFAULT '00000000-0000-0000-0000-000000000000'::uuid");
        var schema = new ResourceDatabasePopulator(new ClassPathResource("db/schema.sql"));
        schema.execute(dataSource);
        jdbc.execute("ALTER TABLE barb_relay_core.delivery_projections DROP COLUMN cancellation_requested_at, DROP COLUMN max_attempts, DROP COLUMN next_attempt_at");
        jdbc.execute("ALTER TABLE barb_relay_core.delivery_projections DROP CONSTRAINT delivery_projections_status_check, ADD CONSTRAINT delivery_projections_status_check CHECK(status IN ('PENDING','SUCCEEDED','DEAD'))");
        schema.execute(dataSource);
        schema.execute(dataSource);
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM information_schema.columns WHERE table_schema='barb_relay_core' AND table_name='delivery_projections' AND column_name='cancellation_requested_at'", Integer.class));
        assertEquals(2, jdbc.queryForObject("SELECT count(*) FROM information_schema.columns WHERE table_schema='barb_relay_core' AND table_name='delivery_projections' AND column_name IN ('max_attempts','next_attempt_at')", Integer.class));
        assertTrue(jdbc.queryForObject("SELECT pg_get_constraintdef(oid) FROM pg_constraint WHERE conrelid='barb_relay_core.delivery_projections'::regclass AND conname='delivery_projections_status_check'", String.class).contains("CANCELLED"));
    }

    @Test void fetchHoldsNoTransactionOrCursorLockAndLostRaceDiscardsPage() throws Exception {
        var entered = new CountDownLatch(1);
        var finish = new CountDownLatch(1);
        var calls = new AtomicInteger();
        var message = message(Instant.now());
        when(client.fetch(any(), any(), anyInt())).thenAnswer(invocation -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            assertFalse(TransactionSynchronizationManager.hasResource(dataSource), "No JDBC connection may remain bound during fetch");
            try (var connection = dataSource.getConnection(); var query = connection.createStatement()) {
                connection.setAutoCommit(false);
                query.execute("SELECT * FROM barb_relay_core.reconciliation_cursors FOR UPDATE NOWAIT");
                connection.rollback();
            }
            if (calls.incrementAndGet() == 1) {
                entered.countDown();assertTrue(finish.await(10, TimeUnit.SECONDS));
            }
            return List.of(message);
        });
        try (var workers = Executors.newSingleThreadExecutor()) {
            var first = workers.submit(service::reconcilePage);
            try {
                assertTrue(entered.await(10, TimeUnit.SECONDS));
                assertFalse(service.reconcilePage());
            } finally { finish.countDown(); }
            assertFalse(first.get(10, TimeUnit.SECONDS));
        }
        assertEquals(1, applied());
        verify(updates, times(1)).apply(message);
        assertEquals(message.updatedAt(), cursor());
    }

    @Test void failedApplyRollsBackBothChangesAndCursor() {
        var first = message(Instant.now());
        var second = message(first.updatedAt().plusSeconds(1));
        when(client.fetch(any(), any(), anyInt())).thenReturn(List.of(first, second));
        doThrow(new IllegalStateException("Simulated projection failure")).when(updates).apply(second);
        assertThrows(IllegalStateException.class, service::reconcilePage);
        assertEquals(0, applied());
        assertEquals(Instant.EPOCH, cursor());
    }

    @Test void fetchFailureLeavesCheckpointAndProjectionUntouched() {
        when(client.fetch(any(), any(), anyInt())).thenThrow(new IllegalStateException("Unavailable"));
        assertThrows(IllegalStateException.class, service::reconcilePage);
        assertEquals(0, applied());assertEquals(Instant.EPOCH, cursor());
    }

    private int applied() {
        return jdbc.queryForObject("SELECT count(*) FROM barb_relay_core.reconciliation_test_applied", Integer.class);
    }

    private Instant cursor() {
        return jdbc.queryForObject("SELECT finalized_at FROM barb_relay_core.reconciliation_cursors WHERE name='barb-relay-delivery-status'", Timestamp.class).toInstant();
    }

    private DeliveryStatusMessage message(Instant at) {
        var time = at.truncatedTo(ChronoUnit.MICROS);
        return new DeliveryStatusMessage(2, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                UUID.randomUUID(), "SUCCEEDED", 1, 1, 200, null, null, time,
                List.of(new DeliveryStatusMessage.Attempt(1, 200, null, time, time, null, null, false)));
    }
}
