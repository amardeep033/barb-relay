package com.barbrelay.delivery.common.config;

import com.barbrelay.delivery.common.telemetry.OutboxAgeMetrics;
import com.barbrelay.delivery.delivery.outbox.Outbox;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import tools.jackson.databind.json.JsonMapper;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class SchedulingIsolationTest {
    @Test
    void blockedPublisherDoesNotDelayOtherScheduledWork() throws Exception {
        var publishing = new CountDownLatch(1);
        var releasePublisher = new CountDownLatch(1);
        var refreshed = new CountDownLatch(1);
        var database = mock(JdbcTemplate.class);
        doAnswer(invocation -> {
            assertTrue(Thread.currentThread().getName().startsWith("barb-relay-delivery-outbox-"));
            publishing.countDown();
            if (!releasePublisher.await(10, TimeUnit.SECONDS))
                throw new IllegalStateException("Test did not release the blocked publisher");
            return List.of();
        }).when(database).query(anyString(), ArgumentMatchers.<RowMapper<Object>>any(), any(UUID.class));
        when(database.queryForObject(anyString(), eq(Double.class), anyString(), anyString(), anyString())).thenAnswer(invocation -> {
            if (publishing.getCount() == 0) {
                assertTrue(Thread.currentThread().getName().startsWith("barb-relay-delivery-metrics-"));
                refreshed.countDown();
            }
            return 0.0;
        });
        new ApplicationContextRunner().withUserConfiguration(SchedulingConfig.class)
                .withPropertyValues("app.outbox.poll-delay-ms=20", "app.telemetry.outbox-refresh-ms=20",
                        "app.reconciliation.initial-delay-ms=0", "app.reconciliation.poll-delay-ms=20")
                .withBean(Outbox.class, () -> new Outbox(database, JsonMapper.builder().build(), mock(RabbitTemplate.class), 1))
                .withBean(OutboxAgeMetrics.class, () -> new OutboxAgeMetrics(database, new SimpleMeterRegistry()))
                .run(context -> {
            try {
                assertTrue(publishing.await(5, TimeUnit.SECONDS), "Publisher must start on its assigned scheduler");
                assertTrue(refreshed.await(5, TimeUnit.SECONDS), "Metrics must refresh while publication is blocked");
                var schedulers = context.getBeansOfType(ThreadPoolTaskScheduler.class);
                assertEquals(3, schedulers.size());
                schedulers.values().forEach(scheduler -> assertEquals(1, scheduler.getScheduledThreadPoolExecutor().getCorePoolSize()));
            } finally {
                releasePublisher.countDown();
            }
        });
    }
}
