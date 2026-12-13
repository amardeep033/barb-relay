package com.barbrelay.core.event;

import java.util.List;
import java.util.concurrent.Callable;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.web.server.ResponseStatusException;
import static org.junit.jupiter.api.Assertions.*;

@Tag("integration")
@EnabledIfEnvironmentVariable(named = "RELAY_REDIS_TEST", matches = "true")
class IngestionRateLimiterRedisTest {
    @Test void bucketIsSharedAcrossInstancesAndRefills() throws Exception {
        int port = Integer.parseInt(System.getenv().getOrDefault("RELAY_REDIS_TEST_PORT", "16379"));
        var factory = new LettuceConnectionFactory(new RedisStandaloneConfiguration("127.0.0.1", port));
        factory.afterPropertiesSet();
        factory.start();
        var redis = new StringRedisTemplate(factory);
        UUID app = UUID.randomUUID(), other = UUID.randomUUID();
        String key = "barb-relay:rate:ingestion:application:" + app;
        String otherKey = "barb-relay:rate:ingestion:application:" + other;
        try {
            var first = new IngestionRateLimiter(redis, 1, 5, 6000);
            var second = new IngestionRateLimiter(redis, 1, 5, 6000);
            try (var executor = Executors.newFixedThreadPool(16)) {
                var tasks = IntStream.range(0, 40).<Callable<Boolean>>mapToObj(requestIndex -> () -> {
                    try { (requestIndex % 2 == 0 ? first : second).enforce(app); return true; }
                    catch (ResponseStatusException ex) { assertEquals(429, ex.getStatusCode().value()); return false; }
                }).toList();
                long admitted = 0;
                for (var result : executor.invokeAll(tasks)) if (result.get()) admitted++;
                assertEquals(5, admitted);
            }
            assertTrue(redis.getExpire(key, TimeUnit.MILLISECONDS) > 0);
            first.enforce(other);
            Thread.sleep(1100);
            second.enforce(app);
        } finally {
            redis.delete(List.of(key, otherKey));
            factory.destroy();
        }
    }
}
