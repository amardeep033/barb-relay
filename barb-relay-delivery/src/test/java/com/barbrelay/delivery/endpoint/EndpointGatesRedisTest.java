package com.barbrelay.delivery.endpoint;

import java.util.ArrayList;
import java.util.concurrent.Callable;
import java.util.UUID;
import java.util.concurrent.Executors;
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
class EndpointGatesRedisTest {
    @Test void permitsAreSharedOwnedAndExpiredAcrossInstances() throws Exception {
        int port = Integer.parseInt(System.getenv().getOrDefault("RELAY_REDIS_TEST_PORT", "16379"));
        var factory = new LettuceConnectionFactory(new RedisStandaloneConfiguration("127.0.0.1", port));
        factory.afterPropertiesSet();
        factory.start();
        var redis = new StringRedisTemplate(factory);
        UUID endpoint = UUID.randomUUID();
        String key = "barb-relay:concurrency:endpoint:" + endpoint;
        try {
            var first = new EndpointGates(redis, 120000);
            var second = new EndpointGates(redis, 120000);
            try (var executor = Executors.newFixedThreadPool(16)) {
                var tasks = IntStream.range(0, 40).<Callable<EndpointGates.Permit>>mapToObj(taskIndex ->
                        () -> (taskIndex % 2 == 0 ? first : second).tryAcquire(endpoint, 3)).toList();
                var results = executor.invokeAll(tasks);
                var permits = new ArrayList<EndpointGates.Permit>();
                for (var result : results) {
                    var permit = result.get();
                    if (permit != null) permits.add(permit);
                }
                assertEquals(3, permits.size());
                assertEquals(3L, redis.opsForZSet().size(key));
                assertTrue(redis.getExpire(key) > 0);
                permits.forEach(EndpointGates.Permit::close);
            }
            var expired = first.tryAcquire(endpoint, 1);
            assertNotNull(expired);
            String staleOwner = redis.opsForZSet().range(key, 0, 0).iterator().next();
            redis.opsForZSet().add(key, staleOwner, 1); // Simulate an expired worker lease before acquiring a replacement permit.
            var replacement = second.tryAcquire(endpoint, 1);
            assertNotNull(replacement);
            expired.close(); // An expired owner must not release the replacement permit.
            assertNull(first.tryAcquire(endpoint, 1));
            replacement.close();
            var last = first.tryAcquire(endpoint, 1);
            assertNotNull(last);
            last.close();
        } finally {
            redis.delete(key);
            factory.destroy();
        }
    }
}
