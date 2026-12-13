package com.barbrelay.core.common.messaging;

import com.barbrelay.contracts.messaging.ProcessingRetryPublisher;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.amqp.rabbit.core.RabbitAdmin;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import static org.junit.jupiter.api.Assertions.*;

@Tag("integration")
@EnabledIfEnvironmentVariable(named = "RELAY_RABBIT_TEST", matches = "true")
class ProcessingRetryBrokerTest {
    @Test void confirmedRetrySurvivesQueueTtlWithIdentityAndCount() {
        String id = UUID.randomUUID().toString();
        String exchangeName = "test.retry." + id;
        String mainName = "test.main." + id;
        String retryName = "test.delayed." + id;
        var factory = new CachingConnectionFactory(
                System.getenv().getOrDefault("RELAY_RABBIT_TEST_HOST", "localhost"),
                Integer.parseInt(System.getenv().getOrDefault("RELAY_RABBIT_TEST_PORT", "5672")));
        factory.setPublisherConfirmType(CachingConnectionFactory.ConfirmType.CORRELATED);
        factory.setPublisherReturns(true);
        var admin = new RabbitAdmin(factory);
        var rabbit = new RabbitTemplate(factory);
        rabbit.setMandatory(true);
        try {
            var exchange = new DirectExchange(exchangeName, false, true);
            var main = QueueBuilder.durable(mainName).build();
            var retry = QueueBuilder.durable(retryName).ttl(200)
                    .deadLetterExchange(exchangeName).deadLetterRoutingKey("main").build();
            admin.declareExchange(exchange);
            admin.declareQueue(main);
            admin.declareQueue(retry);
            admin.declareBinding(BindingBuilder.bind(main).to(exchange).with("main"));
            admin.declareBinding(BindingBuilder.bind(retry).to(exchange).with("retry"));
            var properties = new MessageProperties();
            properties.setMessageId(id);
            var original = new Message(new byte[] {1, 2, 3}, properties);
            assertEquals(ProcessingRetryPublisher.Result.PUBLISHED,
                    new ProcessingRetryPublisher(rabbit).publish(original, exchangeName, "retry", 3));
            Message delivered = rabbit.receive(mainName, 5000);
            assertNotNull(delivered);
            assertArrayEquals(original.getBody(), delivered.getBody());
            assertEquals(id, delivered.getMessageProperties().getMessageId());
            assertEquals(Integer.valueOf(1), (Object) delivered.getMessageProperties().getHeader(ProcessingRetryPublisher.RETRY_COUNT));
            assertNull(original.getMessageProperties().getHeader(ProcessingRetryPublisher.RETRY_COUNT));
        } finally {
            admin.deleteQueue(retryName);
            admin.deleteQueue(mainName);
            admin.deleteExchange(exchangeName);
            factory.destroy();
        }
    }
}
