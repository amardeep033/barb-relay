package com.barbrelay.delivery.common.config;

import com.barbrelay.contracts.messaging.ProcessingRetryPublisher;
import com.barbrelay.contracts.messaging.RabbitMqTopology;
import org.springframework.amqp.core.Declarables;
import org.springframework.amqp.rabbit.config.ContainerCustomizer;
import org.springframework.amqp.rabbit.listener.SimpleMessageListenerContainer;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Service-owned bean wiring; shared broker topology lives in contracts. */
@Configuration
public class RabbitMqConfig {
    @Bean
    Declarables topology(@Value("${app.retry-delay-ms:30000}") int retryDelay,
            @Value("${app.processing-retry.delivery-delay-ms:30000}") int processingDelay,
            @Value("${app.processing-retry.status-delay-ms:30000}") int statusDelay) {
        return RabbitMqTopology.create(retryDelay, processingDelay, statusDelay);
    }

    @Bean
    ProcessingRetryPublisher processingRetryPublisher(RabbitTemplate rabbit) {
        return new ProcessingRetryPublisher(rabbit);
    }

    @Bean
    ContainerCustomizer<SimpleMessageListenerContainer> listenerShutdown(
            @Value("${app.messaging.shutdown-timeout-ms:70000}") long timeoutMs) {
        if (timeoutMs < 65000 || timeoutMs > 90000)
            throw new IllegalArgumentException("Listener shutdown must allow a bounded webhook and finalization");
        return container -> {
            container.setShutdownTimeout(timeoutMs);
            container.setForceStop(false);
        };
    }

}
