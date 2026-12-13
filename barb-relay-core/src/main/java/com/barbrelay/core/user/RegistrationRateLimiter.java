package com.barbrelay.core.user;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

/** Shares one fixed registration window across Core instances without persisting raw IP addresses. */
@Component
public class RegistrationRateLimiter {
    private static final DefaultRedisScript<Long> WINDOW = new DefaultRedisScript<>();
    static {
        WINDOW.setLocation(new ClassPathResource("redis/registration_window.lua"));
        WINDOW.setResultType(Long.class);
    }
    private final StringRedisTemplate redis;
    private final int maximum;
    private final int windowSeconds;

    public RegistrationRateLimiter(StringRedisTemplate redis,
            @Value("${app.registration.rate-limit.requests:5}") int maximum,
            @Value("${app.registration.rate-limit.window-seconds:900}") int windowSeconds) {
        if (maximum < 1 || maximum > 10000 || windowSeconds < 1 || windowSeconds > 86400)
            throw new IllegalArgumentException("Invalid registration rate limit");
        this.redis = redis;
        this.maximum = maximum;
        this.windowSeconds = windowSeconds;
    }

    /** Returns zero when allowed, otherwise the remaining window in seconds. */
    public long retryAfter(String clientAddress) {
        Long result;
        try {
            result = redis.execute(WINDOW, List.of("barb-relay:rate:registration:ip:" + digest(clientAddress)),
                    Integer.toString(maximum), Integer.toString(windowSeconds));
        } catch (DataAccessException failure) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Registration rate limiter unavailable", failure);
        }
        if (result == null || result < 0 || result > windowSeconds)
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Registration rate limiter unavailable");
        return result;
    }

    private static String digest(String clientAddress) {
        if (clientAddress == null || clientAddress.isBlank())
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Client address unavailable");
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(clientAddress.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is required", impossible);
        }
    }
}
