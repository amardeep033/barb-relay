package com.barbrelay.contracts.messaging;

import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.Queue;
import static org.junit.jupiter.api.Assertions.*;

class RabbitMqRetryTopologyTest {
    @Test void statusRetryReturnsToStatusMainAfterDelay() {
        var declarables = RabbitMqTopology.create(10000, 20000, 12345).getDeclarables();
        var queue = declarables.stream().filter(Queue.class::isInstance).map(Queue.class::cast)
                .filter(candidateQueue -> candidateQueue.getName().equals(RabbitMqTopology.STATUS_RETRY_QUEUE)).findFirst().orElseThrow();
        assertEquals(12345, queue.getArguments().get("x-message-ttl"));
        assertEquals(RabbitMqTopology.STATUS_EXCHANGE, queue.getArguments().get("x-dead-letter-exchange"));
        assertEquals(RabbitMqTopology.DELIVERY_COMPLETED_KEY, queue.getArguments().get("x-dead-letter-routing-key"));
        assertTrue(declarables.stream().filter(Binding.class::isInstance).map(Binding.class::cast)
                .anyMatch(binding -> binding.getDestination().equals(RabbitMqTopology.STATUS_RETRY_QUEUE)
                        && binding.getExchange().equals(RabbitMqTopology.RETRY_EXCHANGE)
                        && binding.getRoutingKey().equals(RabbitMqTopology.STATUS_RETRY_KEY)));
    }
    @Test void deliveryProcessingRetryHasIndependentDelayAndReturnsToMain() {
        var declarables = RabbitMqTopology.create(10000, 20000, 12345).getDeclarables();
        var queue = declarables.stream().filter(Queue.class::isInstance).map(Queue.class::cast)
                .filter(candidateQueue -> candidateQueue.getName().equals(RabbitMqTopology.PROCESSING_RETRY_QUEUE)).findFirst().orElseThrow();
        assertEquals(20000, queue.getArguments().get("x-message-ttl"));
        assertEquals(RabbitMqTopology.DELIVERY_EXCHANGE, queue.getArguments().get("x-dead-letter-exchange"));
        assertEquals(RabbitMqTopology.DELIVERY_REQUESTED_KEY, queue.getArguments().get("x-dead-letter-routing-key"));
        assertTrue(declarables.stream().filter(Binding.class::isInstance).map(Binding.class::cast)
                .anyMatch(binding -> binding.getDestination().equals(RabbitMqTopology.PROCESSING_RETRY_QUEUE)
                        && binding.getExchange().equals(RabbitMqTopology.RETRY_EXCHANGE)
                        && binding.getRoutingKey().equals(RabbitMqTopology.PROCESSING_RETRY_KEY)));
    }
}
