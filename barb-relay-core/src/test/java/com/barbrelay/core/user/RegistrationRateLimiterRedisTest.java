package com.barbrelay.core.user;

import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import static org.junit.jupiter.api.Assertions.*;

@Tag("integration")
@EnabledIfEnvironmentVariable(named="RELAY_REDIS_TEST", matches="true")
class RegistrationRateLimiterRedisTest {
    @Test void instancesShareABudgetAndTheWindowExpires() throws Exception {
        int port = Integer.parseInt(System.getenv().getOrDefault("RELAY_REDIS_TEST_PORT", "16379"));
        var connection = new LettuceConnectionFactory("127.0.0.1", port);
        connection.afterPropertiesSet();
        try {
            var redis = new StringRedisTemplate(connection);
            var first = new RegistrationRateLimiter(redis, 2, 2);
            var second = new RegistrationRateLimiter(redis, 2, 2);
            String client = "test-" + UUID.randomUUID();
            assertEquals(0, first.retryAfter(client));
            assertEquals(0, second.retryAfter(client));
            assertTrue(first.retryAfter(client) > 0);
            assertEquals(0, first.retryAfter(client + "-other"));
            long deadline = System.nanoTime() + 4_000_000_000L;
            while (first.retryAfter(client) > 0 && System.nanoTime() < deadline) Thread.sleep(50);
            assertEquals(0, second.retryAfter(client));
        } finally { connection.destroy(); }
    }
}
