package com.barbrelay.contracts.messaging;

import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageBuilder;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;

/** Publishes replacement messages using a processing retry budget independent of webhook attempts. */
public class ProcessingRetryPublisher {
    public static final String RETRY_COUNT = "x-processing-retry-count";
    private static final Logger log = LoggerFactory.getLogger(ProcessingRetryPublisher.class);
    private final RabbitTemplate rabbit;

    public enum Result { PUBLISHED, EXHAUSTED, INVALID, FAILED }

    public ProcessingRetryPublisher(RabbitTemplate rabbit) {
        this.rabbit = rabbit;
    }

    /** Returns PUBLISHED after broker confirmation and routing; the caller acknowledges the original message. */
    public Result publish(Message original, String exchange, String routingKey, int maxRetries) {
        if (maxRetries < 0)
            throw new IllegalArgumentException("Processing retry limit cannot be negative");
        Object header = original.getMessageProperties().getHeaders().get(RETRY_COUNT);
        if (header != null && !(header instanceof Integer)) {
            log.warn("Invalid processing retry count; rejecting message");
            return Result.INVALID;
        }
        int count = header == null ? 0 : (Integer) header;
        if (count < 0) {
            log.warn("Invalid processing retry count; rejecting message");
            return Result.INVALID;
        }
        if (count >= maxRetries) {
            log.error("Processing retry limit reached; sending message to DLQ (limit={})", maxRetries);
            return Result.EXHAUSTED;
        }
        var copy = MessageBuilder.fromClonedMessage(original).setHeader(RETRY_COUNT, count + 1).build();
        return publishCopy(copy, exchange, routingKey);
    }

    /** A deferred command spends neither a webhook attempt nor a processing retry. */
    public Result defer(Message original, String exchange, String routingKey) {
        return publishCopy(MessageBuilder.fromClonedMessage(original).build(), exchange, routingKey);
    }

    private Result publishCopy(Message copy, String exchange, String routingKey) {
        copy.getMessageProperties().setDeliveryMode(MessageDeliveryMode.PERSISTENT);
        copy.getMessageProperties().setExpiration(null); // The queue TTL owns the delay; do not retain a per-message expiration.
        var correlation = new CorrelationData(UUID.randomUUID().toString());
        try {
            rabbit.send(exchange, routingKey, copy, correlation);
            var confirm = correlation.getFuture().get(5, TimeUnit.SECONDS);
            if (!confirm.ack() || correlation.getReturned() != null) {
                log.warn("Processing retry was not routed and confirmed; requeueing original message");
                return Result.FAILED;
            }
            return Result.PUBLISHED;
        } catch (Exception ex) {
            if (ex instanceof InterruptedException)
                Thread.currentThread().interrupt();
            log.warn("Processing retry publish failed; requeueing original message ({})", ex.getClass().getSimpleName());
            return Result.FAILED;
        }
    }
}
