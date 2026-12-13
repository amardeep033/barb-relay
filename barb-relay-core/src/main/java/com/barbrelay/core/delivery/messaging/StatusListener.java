package com.barbrelay.core.delivery.messaging;

import com.barbrelay.contracts.messaging.DeliveryStatusMessage;

import com.barbrelay.contracts.messaging.RabbitMqTopology;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;
import com.rabbitmq.client.Channel;
import java.io.IOException;
import com.barbrelay.contracts.messaging.ProcessingRetryPublisher;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.stereotype.Component;

/** Consumes cumulative status snapshots and acknowledges them after the projection transaction commits. */
@Component
public class StatusListener {
    private final ObjectMapper mapper;
    private final StatusUpdateService service;
    private final ProcessingRetryPublisher retry;
    private final int maxRetries;

    public StatusListener(ObjectMapper mapper, StatusUpdateService service, ProcessingRetryPublisher retry,
            @Value("${app.processing-retry.status-max:10}") int maxRetries) {
        if (maxRetries < 0) throw new IllegalArgumentException("Status retry limit cannot be negative");
        this.mapper = mapper;
        this.service = service;
        this.retry = retry;
        this.maxRetries = maxRetries;
    }

    @RabbitListener(queues = RabbitMqTopology.STATUS_QUEUE)
    public void receive(Message message, Channel channel) throws IOException {
        long tag = message.getMessageProperties().getDeliveryTag();
        DeliveryStatusMessage update;
        try {
            if (message.getBody().length > 524288)
                throw new IllegalArgumentException("Status message is too large");

            update = mapper.readValue(message.getBody(), DeliveryStatusMessage.class);
            if (update == null)
                throw new IllegalArgumentException("Empty message");

            update.validate();
        } catch (JacksonException | IllegalArgumentException ex) {
            // Invalid message contracts cannot be repaired by redelivery; use the configured DLQ.
            channel.basicReject(tag, false);
            return;
        }

        try {
            // Returning through the transactional service proxy completes the commit before ACK.
            service.apply(update);
            channel.basicAck(tag, false);
        } catch (IllegalArgumentException ex) {
            channel.basicReject(tag, false);
        } catch (RuntimeException ex) {
            // Confirm and route the replacement before acknowledging the original; otherwise requeue it.
            var result = retry.publish(message, RabbitMqTopology.RETRY_EXCHANGE, RabbitMqTopology.STATUS_RETRY_KEY, maxRetries);
            switch (result) {
                case PUBLISHED -> channel.basicAck(tag, false);
                case FAILED -> channel.basicNack(tag, false, true);
                case EXHAUSTED, INVALID -> channel.basicReject(tag, false);
            }
        }
    }
}
