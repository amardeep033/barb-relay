package com.barbrelay.delivery.delivery.messaging;

import com.barbrelay.contracts.messaging.DeliveryCommand;
import com.barbrelay.contracts.messaging.DeliveryCancellationCommand;

import com.barbrelay.contracts.messaging.RabbitMqTopology;
import com.barbrelay.delivery.delivery.DeliveryService;
import com.barbrelay.delivery.delivery.DeliveryClaimDeferredException;
import com.barbrelay.delivery.endpoint.RateLimitDeferredException;
import com.barbrelay.delivery.endpoint.ConcurrencyLimitDeferredException;
import com.barbrelay.delivery.endpoint.CircuitOpenDeferredException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;
import com.rabbitmq.client.Channel;
import java.io.IOException;
import com.barbrelay.contracts.messaging.ProcessingRetryPublisher;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.stereotype.Component;

@Component
public class DeliveryListener {
    private final ObjectMapper mapper;
    private final DeliveryService service;
    private final ProcessingRetryPublisher retry;
    private final int maxRetries;

    public DeliveryListener(ObjectMapper mapper, DeliveryService service, ProcessingRetryPublisher retry,
            @Value("${app.processing-retry.delivery-max:10}") int maxRetries) {
        if (maxRetries < 0) throw new IllegalArgumentException("Delivery retry limit cannot be negative");
        this.mapper = mapper;
        this.service = service;
        this.retry = retry;
        this.maxRetries = maxRetries;
    }

    @RabbitListener(queues = RabbitMqTopology.CANCELLATION_QUEUE, concurrency = "1")
    public void cancellation(Message message, Channel channel) throws IOException {
        receive(message, channel);
    }

    @RabbitListener(queues = RabbitMqTopology.DELIVERY_QUEUE)
    public void receive(Message message, Channel channel) throws IOException {
        long tag = message.getMessageProperties().getDeliveryTag();
        DeliveryCommand command = null;
        DeliveryCancellationCommand cancellation = null;
        try {
            if (message.getBody().length > 2_000_000)
                throw new IllegalArgumentException("Delivery command too large");
            var tree = mapper.readTree(message.getBody());
            if (tree != null && tree.has("commandType")) {
                cancellation = mapper.treeToValue(tree, DeliveryCancellationCommand.class);
                cancellation.validate();
            } else command = mapper.readValue(message.getBody(), DeliveryCommand.class);
            if (command == null && cancellation == null)
                throw new IllegalArgumentException("Empty message");
            if (command != null) command.validate();
        } catch (JacksonException | IllegalArgumentException ex) {
            // Invalid message contracts cannot be repaired by redelivery; use the configured DLQ.
            channel.basicReject(tag, false);
            return;
        }

        try {
            // ACK covers success and a durably scheduled retry; terminal failures are dead-lettered.
            boolean dead;
            if (cancellation != null) { service.cancel(cancellation); dead = false; }
            else dead = service.process(command);

            if (dead)
                channel.basicReject(tag, false);
            else
                channel.basicAck(tag, false);
        } catch (RateLimitDeferredException | ConcurrencyLimitDeferredException | CircuitOpenDeferredException | DeliveryClaimDeferredException ex) {
            // Requeue the same attempt without spending either retry budget.
            var result = retry.defer(message, RabbitMqTopology.RETRY_EXCHANGE, RabbitMqTopology.PROCESSING_RETRY_KEY);
            if (result == ProcessingRetryPublisher.Result.PUBLISHED)
                channel.basicAck(tag, false);
            else
                channel.basicNack(tag, false, true);
        } catch (IllegalArgumentException ex) {
            channel.basicReject(tag, false);
        } catch (RuntimeException ex) {
            // Confirm and route the replacement before acknowledging the original; otherwise requeue it.
            var result = retry.publish(message, RabbitMqTopology.RETRY_EXCHANGE, RabbitMqTopology.PROCESSING_RETRY_KEY, maxRetries);
            switch (result) {
                case PUBLISHED -> channel.basicAck(tag, false);
                case FAILED -> channel.basicNack(tag, false, true);
                case EXHAUSTED, INVALID -> channel.basicReject(tag, false);
            }
        }
    }
}
