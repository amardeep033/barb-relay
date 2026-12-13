package com.barbrelay.delivery.endpoint;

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
import static org.junit.jupiter.api.Assertions.*;

@Tag("integration")
@EnabledIfEnvironmentVariable(named = "RELAY_REDIS_TEST", matches = "true")
class EndpointRateLimiterRedisTest {
    @Test void sharedBucketLimitsConcurrentInstancesAndRefills() throws Exception {
        int port = Integer.parseInt(System.getenv().getOrDefault("RELAY_REDIS_TEST_PORT", "16379"));
        var factory = new LettuceConnectionFactory(new RedisStandaloneConfiguration("127.0.0.1", port));
        factory.afterPropertiesSet();
        factory.start();
        var redis = new StringRedisTemplate(factory);
        UUID endpoint = UUID.randomUUID();
        String key = "barb-relay:rate:endpoint:" + endpoint;
        try {
            var first = new EndpointRateLimiter(redis, 1, 1000);
            var second = new EndpointRateLimiter(redis, 1, 1000);
            try (var executor = Executors.newFixedThreadPool(16)) {
                var tasks = IntStream.range(0, 40).<Callable<Boolean>>mapToObj(taskIndex ->
                        () -> (taskIndex % 2 == 0 ? first : second).tryAcquire(endpoint, 5)).toList();
                var results = executor.invokeAll(tasks);
                long admitted = 0;
                for (var result : results) if (result.get()) admitted++;
                assertEquals(5, admitted);
            }
            assertTrue(redis.getExpire(key, TimeUnit.MILLISECONDS) > 0);
            assertTrue(first.tryAcquire(UUID.randomUUID(), 5));
            Thread.sleep(250);
            assertTrue(second.tryAcquire(endpoint, 5));
        } finally {
            redis.delete(key);
            factory.destroy();
        }
    }
}
