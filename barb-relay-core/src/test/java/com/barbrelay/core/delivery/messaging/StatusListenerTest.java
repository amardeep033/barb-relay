package com.barbrelay.core.delivery.messaging;

import com.barbrelay.contracts.messaging.DeliveryStatusMessage;

import com.barbrelay.contracts.messaging.RabbitMqTopology;
import com.barbrelay.contracts.messaging.ProcessingRetryPublisher;
import static org.junit.jupiter.api.Assertions.*;
import tools.jackson.databind.ObjectMapper;
import com.rabbitmq.client.Channel;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.core.ReturnedMessage;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class StatusListenerTest {
    private final ObjectMapper mapper = mock(ObjectMapper.class);
    private final StatusUpdateService service = mock(StatusUpdateService.class);
    private final RabbitTemplate rabbit = mock(RabbitTemplate.class);
    private final Channel channel = mock(Channel.class);
    private final DeliveryStatusMessage update = new DeliveryStatusMessage(2, UUID.randomUUID(), UUID.randomUUID(),
            UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), "SUCCEEDED", 1, 1, 200, null, null,
            Instant.now(), List.of(new DeliveryStatusMessage.Attempt(1, 200, null, Instant.now(), Instant.now(), null, null, false)));
    private Message message;
    private StatusListener listener;

    @BeforeEach void setup() throws Exception {
        var properties = new MessageProperties();
        properties.setDeliveryTag(42);
        message = new Message(new byte[]{1}, properties);
        when(mapper.readValue(message.getBody(), DeliveryStatusMessage.class)).thenReturn(update);
        listener = new StatusListener(mapper, service, new ProcessingRetryPublisher(rabbit), 2);
    }

    @Test void successfulStatusIsAcknowledgedWithoutRetry() throws Exception {
        listener.receive(message, channel);
        verify(service).apply(update);
        verify(channel).basicAck(42, false);
        verifyNoInteractions(rabbit);
    }

    @Test void runtimeFailurePublishesRetryBeforeAcknowledging() throws Exception {
        doThrow(new IllegalStateException("database down")).when(service).apply(update);
        doAnswer(invocation -> {
            Message retry = invocation.getArgument(2);
            assertArrayEquals(message.getBody(), retry.getBody());
            assertEquals(Integer.valueOf(1), (Object) retry.getMessageProperties().getHeader(ProcessingRetryPublisher.RETRY_COUNT));
            assertNull(message.getMessageProperties().getHeader(ProcessingRetryPublisher.RETRY_COUNT));
            CorrelationData correlation = invocation.getArgument(3);
            correlation.getFuture().complete(new CorrelationData.Confirm(true, null));
            return null;
        }).when(rabbit).send(eq(RabbitMqTopology.RETRY_EXCHANGE), eq(RabbitMqTopology.STATUS_RETRY_KEY), any(Message.class), any(CorrelationData.class));
        listener.receive(message, channel);
        var order = inOrder(rabbit, channel);
        order.verify(rabbit).send(eq(RabbitMqTopology.RETRY_EXCHANGE), eq(RabbitMqTopology.STATUS_RETRY_KEY), any(Message.class), any(CorrelationData.class));
        order.verify(channel).basicAck(42, false);
        verify(channel, never()).basicNack(anyLong(), anyBoolean(), anyBoolean());
    }

    @Test void brokerNackRequeuesOriginal() throws Exception {
        doThrow(new IllegalStateException()).when(service).apply(update);
        doAnswer(invocation -> {
            CorrelationData correlation = invocation.getArgument(3);
            correlation.getFuture().complete(new CorrelationData.Confirm(false, "failed"));
            return null;
        }).when(rabbit).send(anyString(), anyString(), any(Message.class), any(CorrelationData.class));
        listener.receive(message, channel);
        verify(channel).basicNack(42, false, true);
        verify(channel, never()).basicAck(anyLong(), anyBoolean());
    }

    @Test void unroutableRetryRequeuesOriginal() throws Exception {
        doThrow(new IllegalStateException()).when(service).apply(update);
        doAnswer(invocation -> {
            CorrelationData correlation = invocation.getArgument(3);
            correlation.setReturned(new ReturnedMessage(message, 312, "NO_ROUTE", "retry", "status.retry"));
            correlation.getFuture().complete(new CorrelationData.Confirm(true, null));
            return null;
        }).when(rabbit).send(anyString(), anyString(), any(Message.class), any(CorrelationData.class));
        listener.receive(message, channel);
        verify(channel).basicNack(42, false, true);
        verify(channel, never()).basicAck(anyLong(), anyBoolean());
    }

    @Test void failedPublishRequeuesOriginal() throws Exception {
        doThrow(new IllegalStateException()).when(service).apply(update);
        doThrow(new IllegalStateException("broker unavailable")).when(rabbit)
                .send(anyString(), anyString(), any(Message.class), any(CorrelationData.class));
        listener.receive(message, channel);
        verify(channel).basicNack(42, false, true);
        verify(channel, never()).basicAck(anyLong(), anyBoolean());
    }

    @Test void exhaustedStatusRetryGoesToDlq() throws Exception {
        message.getMessageProperties().setHeader(ProcessingRetryPublisher.RETRY_COUNT, 2);
        doThrow(new IllegalStateException()).when(service).apply(update);
        listener.receive(message, channel);
        verify(channel).basicReject(42, false);
        verifyNoInteractions(rabbit);
    }

    @Test void invalidStatusIsDeadLetteredWithoutRetry() throws Exception {
        when(mapper.readValue(message.getBody(), DeliveryStatusMessage.class)).thenReturn(null);
        listener.receive(message, channel);
        verify(channel).basicReject(42, false);
        verifyNoInteractions(service, rabbit);
    }
}
