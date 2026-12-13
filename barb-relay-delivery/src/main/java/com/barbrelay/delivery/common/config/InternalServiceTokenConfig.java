package com.barbrelay.delivery.common.config;

import com.barbrelay.contracts.auth.InternalServiceToken;
import java.io.IOException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Each service supplies its own credential settings to the shared implementation. */
@Configuration
public class InternalServiceTokenConfig {
    @Bean
    InternalServiceToken internalServiceToken(@Value("${app.internal.token:}") String configured,
            @Value("${app.internal.key-file:../.local/internal.key}") String filename) throws IOException {
        return new InternalServiceToken(configured, filename);
    }
}
