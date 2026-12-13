package com.barbrelay.delivery.delivery;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import com.barbrelay.contracts.messaging.DeliveryCommand;
import com.barbrelay.contracts.messaging.DeliveryCancellationCommand;
import com.barbrelay.delivery.delivery.client.WebhookSender;
import com.barbrelay.delivery.delivery.dto.WebhookResult;
import com.barbrelay.delivery.delivery.outbox.Outbox;
import com.barbrelay.delivery.delivery.persistence.DeliveryStore;
import com.barbrelay.delivery.endpoint.EndpointCircuitBreaker;
import com.barbrelay.delivery.endpoint.EndpointGates;
import com.barbrelay.delivery.endpoint.EndpointRateLimiter;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.sql.Timestamp;
import tools.jackson.databind.node.ObjectNode;
import java.util.UUID;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.mockito.ArgumentMatchers;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Exercises committed ownership and crash windows using independent PostgreSQL connections. */
@Tag("integration")
@EnabledIfEnvironmentVariable(named = "RELAY_DB_TEST", matches = "true")
class DeliveryClaimDatabaseTest {
    private DriverManagerDataSource dataSource;
    private JdbcTemplate jdbc;
    private DeliveryStore store;
    private TransactionTemplate transactions;
    private DeliveryService service;
    private SimpleMeterRegistry meters;
    private WebhookSender sender;
    private Outbox outbox;
    private DeliveryCommand command;

    @BeforeEach
    void setup() {
        meters = new SimpleMeterRegistry();
        dataSource = new DriverManagerDataSource(System.getenv("RELAY_DB_URL"), System.getenv("RELAY_DB_USER"),
                System.getenv().getOrDefault("RELAY_DB_PASSWORD", ""));
        new ResourceDatabasePopulator(new ClassPathResource("db/schema.sql")).execute(dataSource);
        jdbc = new JdbcTemplate(dataSource);
        var manager = new DataSourceTransactionManager(dataSource);
        transactions = new TransactionTemplate(manager);
        store = new DeliveryStore(jdbc, JsonMapper.builder().build());
        sender = mock(WebhookSender.class);
        outbox = spy(new Outbox(jdbc, JsonMapper.builder().build(), mock(RabbitTemplate.class), 20));
        var redis = mock(StringRedisTemplate.class);
        when(redis.execute(ArgumentMatchers.<RedisScript<Long>>notNull(), anyList(), any(), any(), any())).thenReturn(1L);
        var gates = new EndpointGates(redis, 120000);
        var breakerRedis = mock(StringRedisTemplate.class);
        when(breakerRedis.execute(ArgumentMatchers.<RedisScript<String>>notNull(), anyList(), any(), any(), any())).thenReturn("C:123");
        var breaker = new EndpointCircuitBreaker(breakerRedis, 5, 30000, 120000, 3600000);
        var rateLimiter = mock(EndpointRateLimiter.class);
        when(rateLimiter.tryAcquire(any(), anyInt())).thenReturn(true);
        service = new DeliveryService(store, sender, gates, rateLimiter, breaker, outbox, 1000, 120000, manager, meters);
        command = new DeliveryCommand(1, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                UUID.randomUUID(), "order.created", "https://example.com/webhook", "{}", "encrypted", 1, 10, 2,
                10000, 3, 1, Instant.now());
    }

    @Test
    void slowHttpHasNoTransactionOrRowLockAndAnotherConsumerDefers() throws Exception {
        var entered = new CountDownLatch(1);
        var finish = new CountDownLatch(1);
        when(sender.send(command, 1)).thenAnswer(invocation -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            try (var connection = dataSource.getConnection(); var statement = connection.createStatement()) {
                connection.setAutoCommit(false);
                statement.execute("SELECT id FROM barb_relay_delivery.deliveries WHERE id='" + command.deliveryId() + "' FOR UPDATE NOWAIT");
                connection.rollback();
            }
            entered.countDown();
            assertTrue(finish.await(10, TimeUnit.SECONDS));
            return success();
        });
        try (var workers = Executors.newSingleThreadExecutor()) {
            var first = workers.submit(() -> service.process(command));
            try {
                assertTrue(entered.await(10, TimeUnit.SECONDS));
                assertThrows(DeliveryClaimDeferredException.class, () -> service.process(command));
                assertEquals(0, attempts());
            } finally {
                finish.countDown();
            }
            assertFalse(first.get(10, TimeUnit.SECONDS));
        }
        assertEquals(1, attempts());
        assertTrue(store.seen(command.messageId()));
        assertEquals(1, outgoing());
        assertNull(jdbc.queryForObject("SELECT processing_claim_token FROM barb_relay_delivery.deliveries WHERE id=?", UUID.class, command.deliveryId()));
        assertFalse(service.process(command));
        assertEquals(1, meters.get("barb_relay.delivery.finalized").tag("outcome", "success").counter().count());
        verify(sender, times(1)).send(command, 1);
    }

    @Test
    void redeliveryRecoversACommittedClaimAfterWorkerCrashAndLeaseExpiry() throws Exception {
        UUID abandoned = UUID.randomUUID();
        transactions.executeWithoutResult(status -> {
            store.lock(command);
            assertTrue(store.claim(command.deliveryId(), abandoned, 120000));
        });
        store.releaseClaim(command.deliveryId(), UUID.randomUUID());
        assertTrue(store.ownsClaim(command.deliveryId(), abandoned));
        assertThrows(DeliveryClaimDeferredException.class, () -> service.process(command));
        verifyNoInteractions(sender);
        expire();
        doReturn(success()).when(sender).send(command, 1);
        assertFalse(service.process(command));
        assertEquals(1, attempts());
        assertTrue(store.seen(command.messageId()));
        assertEquals(1, outgoing());
    }

    @Test
    void staleWorkerCannotFinalizeOrReleaseANewerOwnersClaim() throws Exception {
        UUID successor = UUID.randomUUID();
        when(sender.send(command, 1)).thenAnswer(invocation -> {
            expire();
            transactions.executeWithoutResult(status -> {
                store.lock(command);
                assertTrue(store.claim(command.deliveryId(), successor, 120000));
            });
            return success();
        });
        assertThrows(DeliveryClaimDeferredException.class, () -> service.process(command));
        assertEquals(successor, jdbc.queryForObject("SELECT processing_claim_token FROM barb_relay_delivery.deliveries WHERE id=?", UUID.class, command.deliveryId()));
        assertEquals(0, attempts());
        assertFalse(store.seen(command.messageId()));
        assertEquals(0, outgoing());
        expire();
        doReturn(success()).when(sender).send(command, 1);
        assertFalse(service.process(command));
        assertEquals(1, attempts());
        verify(sender, times(2)).send(command, 1);
    }

    @Test
    void finalizationRollbackRetainsClaimAndRetriesTheSameAttemptAfterExpiry() throws Exception {
        doReturn(success()).when(sender).send(command, 1);
        doThrow(new IllegalStateException("Simulated outbox persistence failure")).when(outbox)
                .enqueue(any(), any(), anyString(), anyString(), any());
        assertThrows(IllegalStateException.class, () -> service.process(command));
        assertEquals(0, meters.get("barb_relay.delivery.finalized").tag("outcome", "success").counter().count());
        assertEquals(0, attempts());
        assertFalse(store.seen(command.messageId()));
        assertEquals(0, outgoing());
        assertEquals("PENDING", jdbc.queryForObject("SELECT status FROM barb_relay_delivery.deliveries WHERE id=?", String.class, command.deliveryId()));
        assertNotNull(jdbc.queryForObject("SELECT processing_claim_token FROM barb_relay_delivery.deliveries WHERE id=?", UUID.class, command.deliveryId()));
        assertThrows(DeliveryClaimDeferredException.class, () -> service.process(command));
        expire();
        doCallRealMethod().when(outbox).enqueue(any(), any(), anyString(), anyString(), any());
        assertFalse(service.process(command));
        assertEquals(1, attempts());
        assertEquals(1, outgoing());
        assertEquals(1, meters.get("barb_relay.delivery.finalized").tag("outcome", "success").counter().count());
        verify(sender, times(2)).send(command, 1);
    }

    @Test
    void existingSchemaUpgradeIsIdempotentAndPreservesDelivery() {
        transactions.executeWithoutResult(status -> store.lock(command));
        transactions.executeWithoutResult(status -> {
            try {
                jdbc.execute("ALTER TABLE barb_relay_delivery.deliveries DROP COLUMN processing_claim_token, DROP COLUMN processing_claim_until");
                var schema = new ResourceDatabasePopulator(new ClassPathResource("db/schema.sql"));
                schema.execute(dataSource);
                schema.execute(dataSource);
                assertEquals("PENDING", jdbc.queryForObject("SELECT status FROM barb_relay_delivery.deliveries WHERE id=?", String.class, command.deliveryId()));
                store.lock(command);
                assertTrue(store.claim(command.deliveryId(), UUID.randomUUID(), 120000));
            } finally {
                // Keep destructive schema emulation local to this test transaction.
                status.setRollbackOnly();
            }
        });
    }

    @Test
    void expiredInitialDispatchFinalizesWithoutAnHttpAttempt() {
        command = expiredCommand();
        assertTrue(service.process(command));
        assertEquals(0, attempts());
        var completion = store.statusSnapshot(command.deliveryId());
        completion.validate();
        assertEquals("DELIVERY_EXPIRED", completion.error());
        assertEquals(0, completion.attemptCount());
        assertEquals("DEAD", completion.status());
        assertEquals(1, outgoing());
        assertTrue(service.process(command));
        assertEquals(1, meters.get("barb_relay.delivery.finalized").tag("outcome", "dead").counter().count());
        verifyNoInteractions(sender);
    }

    @Test
    void recoveryExpiresPersistedWorkWithoutAQueuedMessageAndSkipsLiveClaims() {
        command = expiredCommand();
        UUID owner = UUID.randomUUID();
        transactions.executeWithoutResult(transaction -> {
            store.lock(command);
            assertTrue(store.claim(command.deliveryId(), owner, 120000));
        });
        service.finalizeExpired();
        assertEquals(0, outgoing());
        expire();
        service.finalizeExpired();
        service.finalizeExpired();
        assertEquals("DEAD", store.statusSnapshot(command.deliveryId()).status());
        assertEquals(0, attempts());
        assertEquals(1, outgoing());
        assertEquals(1, meters.get("barb_relay.delivery.finalized").tag("outcome", "dead").counter().count());
        verifyNoInteractions(sender);
    }

    @Test
    void cancellationBeforeDispatchCannotBeResurrectedByDelayedOrDuplicateMessages() {
        var cancellation = cancellation();
        service.cancel(cancellation);
        service.cancel(cancellation);
        assertFalse(service.process(command));
        var completion = store.statusSnapshot(command.deliveryId());
        completion.validate();
        assertEquals("CANCELLED", completion.status());
        assertEquals("USER_CANCELLED", completion.error());
        assertEquals(0, completion.attemptCount());
        assertEquals(1, outgoing());
        assertEquals(1, meters.get("barb_relay.delivery.finalized").tag("outcome", "cancelled").counter().count());
        verifyNoInteractions(sender);
    }

    @Test
    void cancellationDuringHttpPreservesItsRealAttemptAndPreventsFurtherAttempts() throws Exception {
        var entered = new CountDownLatch(1);
        var finish = new CountDownLatch(1);
        when(sender.send(command, 1)).thenAnswer(invocation -> {
            entered.countDown();
            assertTrue(finish.await(10, TimeUnit.SECONDS));
            return success();
        });
        try (var worker = Executors.newSingleThreadExecutor()) {
            var processing = worker.submit(() -> service.process(command));
            try {
                assertTrue(entered.await(10, TimeUnit.SECONDS));
                service.cancel(cancellation());
                service.finalizeExpired();
                assertEquals(0, outgoing());
                assertTrue(store.cancellationRequested(command.deliveryId()));
            } finally { finish.countDown(); }
            assertFalse(processing.get(10, TimeUnit.SECONDS));
        }
        var completion = store.statusSnapshot(command.deliveryId());
        completion.validate();
        assertEquals("CANCELLED", completion.status());
        assertEquals(1, completion.attemptCount());
        assertEquals(204, completion.httpStatus());
        assertNull(completion.attempts().getFirst().error());
        assertEquals("USER_CANCELLED", completion.error());
        assertFalse(service.process(command));
        verify(sender, times(1)).send(command, 1);
        assertEquals(1, meters.get("barb_relay.delivery.finalized").tag("outcome", "cancelled").counter().count());
    }

    @Test
    void inFlightSuccessMayCompleteAfterDeadlineWithoutRacingExpiration() throws Exception {
        when(sender.send(command, 1)).thenAnswer(invocation -> {
            jdbc.update("UPDATE barb_relay_delivery.deliveries SET expires_at=clock_timestamp()-interval '1 second' WHERE id=?", command.deliveryId());
            service.finalizeExpired();
            assertEquals(0, outgoing());
            return success();
        });
        assertFalse(service.process(command));
        assertEquals("SUCCEEDED", store.statusSnapshot(command.deliveryId()).status());
        assertEquals(1, attempts());
    }

    @Test
    void cancellationRollbackDoesNotPublishOrRecordATerminalOutcome() {
        doThrow(new IllegalStateException("Outbox unavailable")).when(outbox).enqueue(any(), any(), anyString(), anyString(), any());
        assertThrows(IllegalStateException.class, () -> service.cancel(cancellation()));
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM barb_relay_delivery.deliveries WHERE id=?", Integer.class, command.deliveryId()));
        assertEquals(0, meters.get("barb_relay.delivery.finalized").tag("outcome", "cancelled").counter().count());
    }

    @Test
    void legacyUpgradeBackfillsOriginalDeadlineAndExpiresZeroAttemptWork() {
        Instant original = Instant.now().minusSeconds(90000).truncatedTo(ChronoUnit.MICROS);
        var legacy = (ObjectNode) JsonMapper.builder().build().valueToTree(command);
        legacy.put("schemaVersion", 1);
        legacy.put("createdAt", original.toString());
        legacy.remove("expiresAt");
        jdbc.update("INSERT INTO barb_relay_delivery.deliveries(id,event_id,application_id,endpoint_id,command) VALUES (?,?,?,?,?::jsonb)",
                command.deliveryId(), command.eventId(), command.applicationId(), command.endpointId(), legacy.toString());
        var schema = new ResourceDatabasePopulator(new ClassPathResource("db/schema.sql"));
        schema.execute(dataSource);
        schema.execute(dataSource);
        assertEquals(original.plusSeconds(86400), jdbc.queryForObject("SELECT expires_at FROM barb_relay_delivery.deliveries WHERE id=?", Timestamp.class, command.deliveryId()).toInstant());
        service.finalizeExpired();
        assertEquals("DELIVERY_EXPIRED", store.statusSnapshot(command.deliveryId()).error());
        assertEquals(0, attempts());
        verifyNoInteractions(sender);
    }

    private DeliveryCancellationCommand cancellation() {
        return new DeliveryCancellationCommand(1, "CANCEL", UUID.randomUUID(), command);
    }

    private DeliveryCommand expiredCommand() {
        return new DeliveryCommand(2, command.messageId(), command.deliveryId(), command.eventId(), command.applicationId(),
                command.endpointId(), command.eventType(), command.url(), command.body(), command.signingSecretEncrypted(),
                command.signingSecretVersion(), command.rateLimitPerSecond(), command.concurrencyLimit(), command.timeoutMs(),
                command.maxAttempts(), 1, Instant.now().minusSeconds(30), null, Instant.now().minusSeconds(1));
    }

    private void expire() {
        jdbc.update("UPDATE barb_relay_delivery.deliveries SET processing_claim_until=clock_timestamp()-interval '1 second' WHERE id=?", command.deliveryId());
    }

    private int attempts() {
        return jdbc.queryForObject("SELECT count(*) FROM barb_relay_delivery.delivery_attempts WHERE delivery_id=?", Integer.class, command.deliveryId());
    }

    @Test
    void everyCommittedAttemptPublishesACumulativeStatusAndReconciliationIncludesRetries() throws Exception {
        var failed = new WebhookResult(503, "HTTP 503", true, Instant.now(), Instant.now());
        when(sender.send(command, 1)).thenReturn(failed);
        assertFalse(service.process(command));
        var retry = store.statusSnapshot(command.deliveryId());
        retry.validate();
        assertEquals("RETRY_SCHEDULED", retry.status());
        assertEquals(1, retry.attemptCount());
        assertEquals(command.maxAttempts(), retry.maxAttempts());
        assertNotNull(retry.nextAttemptAt());
        assertEquals(2, outgoing(), "One status snapshot and one retry command must commit together");
        assertTrue(store.statusSnapshots(Instant.EPOCH, new UUID(0, 0), 20).stream()
                .anyMatch(snapshot -> snapshot.messageId().equals(retry.messageId())));
        assertFalse(service.process(command));
        assertEquals(2, outgoing(), "A duplicate command must not emit another status snapshot");
        var next = command.forAttempt(2);
        when(sender.send(command, 2)).thenReturn(success());
        assertFalse(service.process(next));
        var terminal = store.statusSnapshot(command.deliveryId());
        terminal.validate();
        assertEquals("SUCCEEDED", terminal.status());
        assertEquals(List.of(1, 2), terminal.attempts().stream().map(attempt -> attempt.attemptNumber()).toList());
        assertNull(terminal.nextAttemptAt());
        assertNotEquals(retry.messageId(), terminal.messageId());
        assertTrue(terminal.updatedAt().isAfter(retry.updatedAt()));
        assertTrue(store.statusSnapshots(retry.updatedAt(), retry.deliveryId(), 20).stream()
                .anyMatch(snapshot -> snapshot.messageId().equals(terminal.messageId())));
        assertEquals(3, outgoing());
    }

    @Test
    void statusFeedCannotAdvancePastALaterCommittingAttempt() throws Exception {
        var firstWritten = new CountDownLatch(1);
        var releaseFirst = new CountDownLatch(1);
        var secondStarted = new CountDownLatch(1);
        var other = new DeliveryCommand(1, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                command.applicationId(), UUID.randomUUID(), "order.created", "https://example.com/webhook", "{}",
                "encrypted", 1, 10, 2, 10000, 3, 1, Instant.now());
        var before = jdbc.queryForObject("SELECT clock_timestamp()", Timestamp.class).toInstant();
        try (var workers = Executors.newFixedThreadPool(2)) {
            var first = workers.submit(() -> transactions.executeWithoutResult(transaction -> {
                var row = store.lock(command);
                store.result(row, 1, "RETRY_SCHEDULED", new WebhookResult(503, "HTTP 503", true,
                        Instant.now(), Instant.now()), Instant.now().plusSeconds(30));
                firstWritten.countDown();
                try { assertTrue(releaseFirst.await(10, TimeUnit.SECONDS)); }
                catch (InterruptedException failure) { Thread.currentThread().interrupt(); throw new IllegalStateException(failure); }
            }));
            assertTrue(firstWritten.await(10, TimeUnit.SECONDS));
            var second = workers.submit(() -> transactions.executeWithoutResult(transaction -> {
                var row = store.lock(other);
                secondStarted.countDown();
                store.result(row, 1, "SUCCEEDED", success(), null);
            }));
            try {
                assertTrue(secondStarted.await(10, TimeUnit.SECONDS));
                assertTrue(store.statusSnapshots(before, new UUID(0, 0), 20).isEmpty(),
                        "A later transaction must not publish a feed position ahead of the blocked commit");
            } finally { releaseFirst.countDown(); }
            first.get(10, TimeUnit.SECONDS);
            second.get(10, TimeUnit.SECONDS);
        }
        var page = store.statusSnapshots(before, new UUID(0, 0), 20);
        assertEquals(List.of(command.deliveryId(), other.deliveryId()), page.stream().map(snapshot -> snapshot.deliveryId()).toList());
        page.forEach(snapshot -> snapshot.validate());
        assertTrue(page.get(1).updatedAt().isAfter(page.get(0).updatedAt()));
    }

    @Test
    void retryStatusPublicationFailureRollsBackAttemptStateAndRetryCommand() throws Exception {
        when(sender.send(command, 1)).thenReturn(new WebhookResult(503, "HTTP 503", true, Instant.now(), Instant.now()));
        doThrow(new IllegalStateException("Outbox insert failed")).when(outbox)
                .enqueue(any(), any(), eq("barb-relay.status"), eq("delivery.status.updated"), any());
        assertThrows(IllegalStateException.class, () -> service.process(command));
        assertEquals(0, attempts());
        assertEquals(0, outgoing());
        assertFalse(store.seen(command.messageId()));
        assertEquals(0L, jdbc.queryForObject("SELECT status_sequence FROM barb_relay_delivery.deliveries WHERE id=?", Long.class, command.deliveryId()));
        assertEquals("PENDING", jdbc.queryForObject("SELECT status FROM barb_relay_delivery.deliveries WHERE id=?", String.class, command.deliveryId()));
    }

    @Test
    void existingSchemaBackfillsStableStatusIdentityWithoutChangingAttemptHistory() throws Exception {
        when(sender.send(command, 1)).thenReturn(success());
        service.process(command);
        UUID legacyCompletion = jdbc.queryForObject("SELECT completion_message_id FROM barb_relay_delivery.deliveries WHERE id=?", UUID.class, command.deliveryId());
        jdbc.execute("ALTER TABLE barb_relay_delivery.deliveries DROP COLUMN status_message_id");
        var schema = new ResourceDatabasePopulator(new ClassPathResource("db/schema.sql"));
        schema.execute(dataSource);
        schema.execute(dataSource);
        var snapshot = store.statusSnapshot(command.deliveryId());
        snapshot.validate();
        assertEquals(legacyCompletion, snapshot.messageId());
        assertEquals(1, snapshot.attemptCount());
        assertEquals(1, attempts());
        assertEquals("SUCCEEDED", snapshot.status());
    }

    private int outgoing() {
        return jdbc.queryForObject("SELECT count(*) FROM barb_relay_delivery.outbox_messages WHERE aggregate_id=?", Integer.class, command.deliveryId());
    }

    private WebhookResult success() {
        return new WebhookResult(204, null, false, Instant.now(), Instant.now());
    }
}
