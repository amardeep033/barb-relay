package com.barbrelay.delivery.delivery;

import org.mockito.ArgumentMatchers;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import com.barbrelay.contracts.messaging.DeliveryCommand;
import com.barbrelay.contracts.messaging.DeliveryStatusMessage;

import com.barbrelay.delivery.delivery.client.WebhookSender;
import com.barbrelay.delivery.delivery.dto.DeliveryRecord;
import com.barbrelay.delivery.delivery.dto.WebhookResult;
import com.barbrelay.delivery.delivery.outbox.Outbox;
import com.barbrelay.delivery.delivery.persistence.DeliveryStore;
import com.barbrelay.delivery.endpoint.EndpointGates;
import com.barbrelay.delivery.endpoint.EndpointRateLimiter;
import com.barbrelay.delivery.endpoint.RateLimitDeferredException;
import com.barbrelay.delivery.endpoint.ConcurrencyLimitDeferredException;
import com.barbrelay.delivery.endpoint.EndpointCircuitBreaker;
import com.barbrelay.delivery.endpoint.CircuitOpenDeferredException;
import java.time.Instant;
import java.util.UUID;
import java.util.stream.IntStream;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.*;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class DeliveryServiceTest {
    @Mock DeliveryStore store;
    @Mock WebhookSender sender;
    @Mock Outbox outbox;
    @Mock EndpointRateLimiter rateLimiter;
    @Mock StringRedisTemplate redis;
    @Mock StringRedisTemplate breakerRedis;
    DeliveryService service;
    private SimpleMeterRegistry meters;
    DeliveryCommand command;

    @BeforeEach
    void setUp() {
        meters = new SimpleMeterRegistry();
        service = new DeliveryService(store, sender, new EndpointGates(redis, 120000), rateLimiter,
                new EndpointCircuitBreaker(breakerRedis, 5, 30000, 120000, 3600000), outbox, 1000, 120000, new TestTransactionManager(), meters);
        lenient().when(redis.execute(ArgumentMatchers.<RedisScript<Long>>notNull(), anyList(), any(), any(), any())).thenReturn(1L);
        lenient().when(breakerRedis.execute(ArgumentMatchers.<RedisScript<String>>notNull(), anyList(), any(), any(), any())).thenReturn("C:123");
        lenient().when(store.claim(any(), any(), anyLong())).thenReturn(true);
        lenient().when(store.ownsClaim(any(), any())).thenReturn(true);
        lenient().when(rateLimiter.tryAcquire(any(), anyInt())).thenReturn(true);
        command =
                new DeliveryCommand(
                        1,
                        UUID.randomUUID(),
                        UUID.randomUUID(),
                        UUID.randomUUID(),
                        UUID.randomUUID(),
                        UUID.randomUUID(),
                        "order.created",
                        "https://example.com/hook",
                        "{}",
                        "encrypted",
                        1,
                        10,
                        2,
                        10000,
                        3,
                        1,
                        Instant.now());
    }

    @Test
    void openCircuitDefersWithoutSpendingRateTokenOrRecordingAttempt() {
        when(store.lock(command)).thenReturn(new DeliveryRecord(command.deliveryId(), command, "PENDING", 0, 0));
        when(breakerRedis.execute(ArgumentMatchers.<RedisScript<String>>notNull(), anyList(), any(), any(), any())).thenReturn("");
        assertThrows(CircuitOpenDeferredException.class, () -> service.process(command));
        verifyNoInteractions(sender, outbox, rateLimiter);
        verify(store, never()).result(any(), anyInt(), any(), any(), any());
        verify(store, never()).processed(any(), any());
    }

    @Test
    void concurrencyLimitDefersWithoutRecordingAnAttemptOrSpendingRateToken() {
        when(store.lock(command)).thenReturn(new DeliveryRecord(command.deliveryId(), command, "PENDING", 0, 0));
        when(redis.execute(ArgumentMatchers.<RedisScript<Long>>notNull(), anyList(), any(), any(), any())).thenReturn(0L);
        assertThrows(ConcurrencyLimitDeferredException.class, () -> service.process(command));
        verifyNoInteractions(sender, outbox, rateLimiter);
        verify(store, never()).result(any(), anyInt(), any(), any(), any());
        verify(store, never()).processed(any(), any());
    }

    @Test
    void rateLimitDefersWithoutRecordingAnAttempt() {
        when(store.lock(command)).thenReturn(new DeliveryRecord(command.deliveryId(), command, "PENDING", 0, 0));
        when(rateLimiter.tryAcquire(command.endpointId(), command.rateLimitPerSecond())).thenReturn(false);
        assertThrows(RateLimitDeferredException.class, () -> service.process(command));
        verifyNoInteractions(sender, outbox);
        verify(store, never()).result(any(), anyInt(), any(), any(), any());
        verify(store, never()).processed(any(), any());
    }

    @Test
    void redisFailureDefersWithoutRecordingAnAttempt() {
        when(store.lock(command)).thenReturn(new DeliveryRecord(command.deliveryId(), command, "PENDING", 0, 0));
        when(rateLimiter.tryAcquire(command.endpointId(), command.rateLimitPerSecond())).thenThrow(new IllegalStateException("Redis unavailable"));
        assertThrows(IllegalStateException.class, () -> service.process(command));
        verifyNoInteractions(sender, outbox);
        verify(store, never()).result(any(), anyInt(), any(), any(), any());
    }

    @Test
    void timeoutRetainsThePermitUntilItsLeaseExpires() throws Exception {
        when(store.lock(command)).thenReturn(new DeliveryRecord(command.deliveryId(), command, "PENDING", 0, 0));
        var result = new WebhookResult(null, "Request timed out", true, Instant.now(), Instant.now(), null, null, false, true);
        when(store.statusSnapshot(command.deliveryId())).thenReturn(completion("RETRY_SCHEDULED", 1, null, result.error()));
        when(sender.send(command, 1)).thenReturn(result);
        assertFalse(service.process(command));
        verify(redis, never()).execute(ArgumentMatchers.<RedisScript<Long>>notNull(), anyList(), anyString());
        verify(store).result(any(), eq(1), eq("RETRY_SCHEDULED"), eq(result), notNull());
        assertEquals(0, meters.get("barb_relay.delivery.finalized").tag("outcome", "success").counter().count());
        assertEquals(0, meters.get("barb_relay.delivery.finalized").tag("outcome", "dead").counter().count());
    }

    @Test
    void failedPermitReleaseDoesNotRollbackSuccessfulWebhook() throws Exception {
        when(store.lock(command)).thenReturn(new DeliveryRecord(command.deliveryId(), command, "PENDING", 0, 0));
        when(sender.send(command, 1)).thenReturn(new WebhookResult(204, null, false, Instant.now(), Instant.now()));
        when(store.statusSnapshot(command.deliveryId())).thenReturn(completion("SUCCEEDED", 1, 204, null));
        when(redis.execute(ArgumentMatchers.<RedisScript<Long>>notNull(), anyList(), anyString())).thenThrow(new IllegalStateException("Redis unavailable"));
        assertFalse(service.process(command));
        verify(store).result(any(), eq(1), eq("SUCCEEDED"), any(), isNull());
    }

    @Test
    void duplicateSucceededDeliveryNeverCallsTheEndpointAgain() {
        when(store.lock(command))
                .thenReturn(new DeliveryRecord(command.deliveryId(), command, "SUCCEEDED", 1, 1));
        assertFalse(service.process(command));
        verifyNoInteractions(sender, outbox);
        assertEquals(0, meters.get("barb_relay.delivery.finalized").tag("outcome", "success").counter().count());
        verify(store).processed(command.messageId(), command.deliveryId());
    }

    @Test
    void transientFailurePublishesStatusAlongsideTheInternalRetry() throws Exception {
        when(store.lock(command))
                .thenReturn(new DeliveryRecord(command.deliveryId(), command, "PENDING", 0, 0));
        var result = new WebhookResult(503, "HTTP 503", true, Instant.now(), Instant.now());
        when(store.statusSnapshot(command.deliveryId())).thenReturn(completion("RETRY_SCHEDULED", 1, 503, result.error()));
        when(sender.send(command, 1)).thenReturn(result);
        assertFalse(service.process(command));
        verify(store).result(any(), eq(1), eq("RETRY_SCHEDULED"), eq(result), notNull());
        assertEquals(0, meters.get("barb_relay.delivery.finalized").tag("outcome", "success").counter().count());
        assertEquals(0, meters.get("barb_relay.delivery.finalized").tag("outcome", "dead").counter().count());
        var retry = ArgumentCaptor.forClass(DeliveryCommand.class);
        verify(outbox)
                .enqueue(
                        any(),
                        eq(command.deliveryId()),
                        eq("barb-relay.retry"),
                        eq("delivery.retry"),
                        retry.capture());
        assertEquals(2, retry.getValue().attemptNumber());
        assertNotEquals(command.messageId(), retry.getValue().messageId());
        assertEquals(command.deliveryId(), retry.getValue().deliveryId());
        verify(outbox).enqueue(any(), eq(command.deliveryId()), eq("barb-relay.status"), eq("delivery.status.updated"), any(DeliveryStatusMessage.class));
    }

    @Test
    void retryExhaustionIsDeadWithoutAnotherRetry() throws Exception {
        var last = command.forAttempt(3);
        when(store.lock(last))
                .thenReturn(
                        new DeliveryRecord(command.deliveryId(), command, "RETRY_SCHEDULED", 2, 2));
        var result = new WebhookResult(503, "HTTP 503", true, Instant.now(), Instant.now());
        when(sender.send(command, 3)).thenReturn(result);
        when(store.statusSnapshot(command.deliveryId()))
                .thenReturn(completion("DEAD", 3, 503, "HTTP 503"));
        assertTrue(service.process(last));
        assertEquals(1, meters.get("barb_relay.delivery.finalized").tag("outcome", "dead").counter().count());
        verify(store).result(any(), eq(3), eq("DEAD"), eq(result), isNull());
        verify(outbox, never()).enqueue(any(), any(), eq("barb-relay.retry"), any(), any());
    }

    @Test
    void permanentFailureDoesNotRetry() throws Exception {
        when(store.lock(command))
                .thenReturn(new DeliveryRecord(command.deliveryId(), command, "PENDING", 0, 0));
        when(sender.send(command, 1))
                .thenReturn(
                        new WebhookResult(400, "HTTP 400", false, Instant.now(), Instant.now()));
        when(store.statusSnapshot(command.deliveryId()))
                .thenReturn(completion("DEAD", 1, 400, "HTTP 400"));
        assertTrue(service.process(command));
        verify(outbox, never()).enqueue(any(), any(), eq("barb-relay.retry"), any(), any());
    }

    @Test
    void blockedDestinationBecomesDeadWithoutRetry() throws Exception {
        when(store.lock(command)).thenReturn(new DeliveryRecord(command.deliveryId(), command, "PENDING", 0, 0));
        var result = new WebhookResult(null, "Webhook destination is not allowed", false, Instant.now(), Instant.now());
        when(sender.send(command, 1)).thenReturn(result);
        when(store.statusSnapshot(command.deliveryId())).thenReturn(completion("DEAD", 1, null, result.error()));
        assertTrue(service.process(command));
        verify(store).result(any(), eq(1), eq("DEAD"), eq(result), isNull());
        verify(outbox, never()).enqueue(any(), any(), eq("barb-relay.retry"), any(), any());
    }

    @Test
    void futureAttemptIsRejectedBeforeSending() {
        var future = command.forAttempt(3);
        when(store.lock(future))
                .thenReturn(new DeliveryRecord(command.deliveryId(), command, "PENDING", 0, 0));
        assertThrows(IllegalArgumentException.class, () -> service.process(future));
        verifyNoInteractions(sender, outbox);
    }

    @Test
    void successPublishesAStatusWithoutARetry() throws Exception {
        when(store.lock(command))
                .thenReturn(new DeliveryRecord(command.deliveryId(), command, "PENDING", 0, 0));
        var result = new WebhookResult(204, null, false, Instant.now(), Instant.now());
        when(sender.send(command, 1)).thenReturn(result);
        var completion = completion("SUCCEEDED", 1, 204, null);
        when(store.statusSnapshot(command.deliveryId())).thenReturn(completion);
        assertFalse(service.process(command));
        verify(outbox)
                .enqueue(
                        eq(completion.messageId()),
                        eq(command.deliveryId()),
                        eq("barb-relay.status"),
                        eq("delivery.status.updated"),
                        eq(completion));
        verify(store).result(any(), eq(1), eq("SUCCEEDED"), eq(result), isNull());
        assertEquals(1, meters.get("barb_relay.delivery.finalized").tag("outcome", "success").counter().count());
        verify(outbox, never()).enqueue(any(), any(), eq("barb-relay.retry"), any(), any());
    }

    @Test
    void retryClassificationMatchesDeliveryPolicy() {
        for (int code : new int[] {408, 425, 429, 500, 502, 503, 504})
            assertTrue(WebhookSender.retryable(code));
        for (int code : new int[] {200, 204, 301, 302, 400, 401, 403, 404, 422})
            assertFalse(WebhookSender.retryable(code));
    }

    @Test
    void activeClaimDefersBeforeEndpointControlsAndSending() {
        when(store.lock(command)).thenReturn(new DeliveryRecord(command.deliveryId(), command, "PENDING", 0, 0));
        when(store.claim(any(), any(), anyLong())).thenReturn(false);
        assertThrows(DeliveryClaimDeferredException.class, () -> service.process(command));
        verifyNoInteractions(sender, redis, breakerRedis, rateLimiter, outbox);
        verify(store, never()).processed(any(), any());
    }

    @Test
    void expiredOwnerCannotPersistAttemptOrAcknowledge() throws Exception {
        when(store.lock(command)).thenReturn(new DeliveryRecord(command.deliveryId(), command, "PENDING", 0, 0));
        when(sender.send(command, 1)).thenReturn(new WebhookResult(204, null, false, Instant.now(), Instant.now()));
        when(store.ownsClaim(any(), any())).thenReturn(false);
        assertThrows(DeliveryClaimDeferredException.class, () -> service.process(command));
        verify(store, never()).result(any(), anyInt(), any(), any(), any());
        verify(store, never()).processed(any(), any());
        verify(store, never()).releaseClaim(any(), any());
        verifyNoInteractions(outbox);
    }

    @Test
    void onlyDatabasePhasesRunInsideATransaction() throws Exception {
        when(store.lock(command)).thenAnswer(invocation -> {
            assertTrue(TransactionSynchronizationManager.isActualTransactionActive());
            return new DeliveryRecord(command.deliveryId(), command, "PENDING", 0, 0);
        });
        when(sender.send(command, 1)).thenAnswer(invocation -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            return new WebhookResult(204, null, false, Instant.now(), Instant.now());
        });
        when(store.statusSnapshot(command.deliveryId())).thenReturn(completion("SUCCEEDED", 1, 204, null));
        doAnswer(invocation -> {
            assertTrue(TransactionSynchronizationManager.isActualTransactionActive());
            return null;
        }).when(store).result(any(), anyInt(), any(), any(), any());
        assertFalse(service.process(command));
        assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
    }

    @Test
    void preSendDeferralReleasesOnlyItsOwnClaim() {
        when(store.lock(command)).thenReturn(new DeliveryRecord(command.deliveryId(), command, "PENDING", 0, 0));
        when(rateLimiter.tryAcquire(any(), anyInt())).thenReturn(false);
        assertThrows(RateLimitDeferredException.class, () -> service.process(command));
        var token = ArgumentCaptor.forClass(UUID.class);
        verify(store).claim(eq(command.deliveryId()), token.capture(), eq(120000L));
        verify(store).releaseClaim(command.deliveryId(), token.getValue());
    }

    private static class TestTransactionManager extends AbstractPlatformTransactionManager {
        @Override protected Object doGetTransaction() { return new Object(); }
        @Override protected void doBegin(Object transaction, TransactionDefinition definition) {}
        @Override protected void doCommit(DefaultTransactionStatus status) {}
        @Override protected void doRollback(DefaultTransactionStatus status) {}
    }

    private DeliveryStatusMessage completion(String status, int count, Integer http, String error) {
        var now = Instant.now();
        var attempts =
                IntStream.rangeClosed(1, count)
                        .mapToObj(
                                attemptNumber ->
                                        new DeliveryStatusMessage.Attempt(
                                                attemptNumber,
                                                attemptNumber == count ? http : Integer.valueOf(503),
                                                attemptNumber == count ? error : "HTTP 503",
                                                now,
                                                now,
                                                null,
                                                null,
                                                false))
                        .toList();
        return new DeliveryStatusMessage(
                4,
                UUID.randomUUID(),
                command.deliveryId(),
                command.eventId(),
                command.applicationId(),
                command.endpointId(),
                status,
                count,
                count,
                http,
                error,
                status.equals("RETRY_SCHEDULED") ? now.plusSeconds(1) : null,
                now,
                attempts, command.maxAttempts());
    }
}
