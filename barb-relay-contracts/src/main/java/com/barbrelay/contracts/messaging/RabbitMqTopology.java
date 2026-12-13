package com.barbrelay.contracts.messaging;

import org.springframework.amqp.core.*;

public final class RabbitMqTopology {
    public static final String DELIVERY_EXCHANGE = "barb-relay.delivery";
    public static final String RETRY_EXCHANGE = "barb-relay.retry";
    public static final String STATUS_EXCHANGE = "barb-relay.status";
    public static final String DELIVERY_QUEUE = "barb-relay.delivery.main";
    public static final String CANCELLATION_QUEUE = "barb-relay.delivery.cancel";
    public static final String CANCELLATION_KEY = "delivery.cancel.requested";
    public static final String STATUS_QUEUE = "barb-relay.status.main";

    public static final String DEAD_EXCHANGE = "barb-relay.dead";
    public static final String RETRY_QUEUE = "barb-relay.delivery.retry";
    public static final String PROCESSING_RETRY_QUEUE = "barb-relay.delivery.processing.retry";
    public static final String STATUS_RETRY_QUEUE = "barb-relay.status.retry";
    public static final String DELIVERY_DLQ = "barb-relay.delivery.dlq";
    public static final String STATUS_DLQ = "barb-relay.status.dlq";
    public static final String DELIVERY_REQUESTED_KEY = "delivery.requested";
    public static final String DELIVERY_RETRY_KEY = "delivery.retry";
    public static final String PROCESSING_RETRY_KEY = "delivery.processing.retry";
    public static final String STATUS_RETRY_KEY = "status.retry";
    public static final String DELIVERY_DEAD_KEY = "delivery.dead";
    public static final String DELIVERY_STATUS_UPDATED_KEY = "delivery.status.updated";
    // Retain the legacy binding for queued completions and existing retry-queue dead lettering.
    public static final String DELIVERY_COMPLETED_KEY = "delivery.completed";
    public static final String STATUS_DEAD_KEY = "status.dead";

    private RabbitMqTopology() {}

    public static Declarables create(int retryDelay, int processingDelay, int statusDelay) {
        if (retryDelay <= 0 || processingDelay <= 0 || statusDelay <= 0)
            throw new IllegalArgumentException("Retry delays must be positive");

        var delivery = new DirectExchange(DELIVERY_EXCHANGE, true, false);
        var retry = new DirectExchange(RETRY_EXCHANGE, true, false);
        var status = new DirectExchange(STATUS_EXCHANGE, true, false);
        var dead = new DirectExchange(DEAD_EXCHANGE, true, false);

        var main = QueueBuilder.durable(DELIVERY_QUEUE)
                .deadLetterExchange(dead.getName())
                .deadLetterRoutingKey(DELIVERY_DEAD_KEY)
                .build();

        var cancellations = QueueBuilder.durable(CANCELLATION_QUEUE).deadLetterExchange(dead.getName())
                .deadLetterRoutingKey(DELIVERY_DEAD_KEY).build();

        var delayed = QueueBuilder.durable(RETRY_QUEUE)
                .ttl(retryDelay)
                .deadLetterExchange(delivery.getName())
                .deadLetterRoutingKey(DELIVERY_REQUESTED_KEY)
                .build();

        var processing_retry = QueueBuilder.durable(PROCESSING_RETRY_QUEUE)
                .ttl(processingDelay)
                .deadLetterExchange(delivery.getName())
                .deadLetterRoutingKey(DELIVERY_REQUESTED_KEY)
                .build();

        var dlq = QueueBuilder.durable(DELIVERY_DLQ)
                .build();

        var updates = QueueBuilder.durable(STATUS_QUEUE)
                .deadLetterExchange(dead.getName())
                .deadLetterRoutingKey(STATUS_DEAD_KEY)
                .build();

        var status_retry = QueueBuilder.durable(STATUS_RETRY_QUEUE)
                .ttl(statusDelay)
                .deadLetterExchange(status.getName())
                .deadLetterRoutingKey(DELIVERY_COMPLETED_KEY)
                .build();

        var status_dlq = QueueBuilder.durable(STATUS_DLQ)
                .build();

        return new Declarables(delivery, retry, status, dead, main, cancellations, delayed, processing_retry, dlq, updates, status_retry, status_dlq,
                BindingBuilder.bind(cancellations).to(delivery).with(CANCELLATION_KEY),
                BindingBuilder.bind(main).to(delivery).with(DELIVERY_REQUESTED_KEY),
                BindingBuilder.bind(delayed).to(retry).with(DELIVERY_RETRY_KEY),
                BindingBuilder.bind(processing_retry).to(retry).with(PROCESSING_RETRY_KEY),
                BindingBuilder.bind(dlq).to(dead).with(DELIVERY_DEAD_KEY),
                BindingBuilder.bind(updates).to(status).with(DELIVERY_COMPLETED_KEY),
                BindingBuilder.bind(updates).to(status).with(DELIVERY_STATUS_UPDATED_KEY),
                BindingBuilder.bind(status_retry).to(retry).with(STATUS_RETRY_KEY),
                BindingBuilder.bind(status_dlq).to(dead).with(STATUS_DEAD_KEY));
    }
}
