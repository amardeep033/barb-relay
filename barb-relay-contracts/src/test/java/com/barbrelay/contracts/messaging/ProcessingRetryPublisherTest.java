package com.barbrelay.contracts.messaging;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageBuilder;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class ProcessingRetryPublisherTest {
    @Test
    void processingRetryPreservesMessageIdentityAndTraceWithoutMutatingOriginal() {
        RabbitTemplate rabbit = confirmedTemplate();
        var original = originalMessage();
        var publisher = new ProcessingRetryPublisher(rabbit);
        assertEquals(ProcessingRetryPublisher.Result.PUBLISHED,
                publisher.publish(original, RabbitMqTopology.RETRY_EXCHANGE, RabbitMqTopology.PROCESSING_RETRY_KEY, 5));
        var sent = ArgumentCaptor.forClass(Message.class);
        verify(rabbit).send(eq(RabbitMqTopology.RETRY_EXCHANGE), eq(RabbitMqTopology.PROCESSING_RETRY_KEY),
                sent.capture(), any(CorrelationData.class));
        assertEquals("message-id", sent.getValue().getMessageProperties().getMessageId());
        assertEquals("saved-context", sent.getValue().getMessageProperties().getHeader("traceparent"));
        assertEquals(3, (Integer) sent.getValue().getMessageProperties().getHeader(ProcessingRetryPublisher.RETRY_COUNT));
        assertNull(sent.getValue().getMessageProperties().getExpiration());
        assertEquals(2, (Integer) original.getMessageProperties().getHeader(ProcessingRetryPublisher.RETRY_COUNT));
        assertEquals("100", original.getMessageProperties().getExpiration());
    }

    @Test
    void deferralKeepsProcessingRetryBudgetUnchanged() {
        RabbitTemplate rabbit = confirmedTemplate();
        var publisher = new ProcessingRetryPublisher(rabbit);
        assertEquals(ProcessingRetryPublisher.Result.PUBLISHED,
                publisher.defer(originalMessage(), RabbitMqTopology.RETRY_EXCHANGE, RabbitMqTopology.PROCESSING_RETRY_KEY));
        var sent = ArgumentCaptor.forClass(Message.class);
        verify(rabbit).send(anyString(), anyString(), sent.capture(), any(CorrelationData.class));
        assertEquals(2, (Integer) sent.getValue().getMessageProperties().getHeader(ProcessingRetryPublisher.RETRY_COUNT));
    }

    private RabbitTemplate confirmedTemplate() {
        var rabbit = mock(RabbitTemplate.class);
        doAnswer(invocation -> {
            CorrelationData correlation = invocation.getArgument(3);
            correlation.getFuture().complete(new CorrelationData.Confirm(true, null));
            return null;
        }).when(rabbit).send(anyString(), anyString(), any(Message.class), any(CorrelationData.class));
        return rabbit;
    }

    private Message originalMessage() {
        return MessageBuilder.withBody(new byte[]{1}).setMessageId("message-id")
                .setHeader("traceparent", "saved-context").setHeader(ProcessingRetryPublisher.RETRY_COUNT, 2)
                .setExpiration("100").build();
    }
}
