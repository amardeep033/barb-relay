package com.barbrelay.delivery.delivery.outbox;

import org.mockito.ArgumentMatchers;

import io.opentelemetry.api.common.AttributeKey;
import com.barbrelay.contracts.telemetry.TraceContext;
import tools.jackson.databind.ObjectMapper;
import io.opentelemetry.api.GlobalOpenTelemetry;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.sdk.OpenTelemetrySdk;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import java.sql.ResultSet;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.test.util.ReflectionTestUtils;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class OutboxTracingTest {
    final JdbcTemplate db = mock(JdbcTemplate.class);
    final RabbitTemplate rabbit = mock(RabbitTemplate.class);
    final InMemorySpanExporter exporter = InMemorySpanExporter.create();
    SdkTracerProvider provider;
    Outbox outbox;
    final UUID event = UUID.randomUUID(), delivery = UUID.randomUUID();
    final List<String> observedTraces = new ArrayList<>();

    @BeforeEach void setup() {
        GlobalOpenTelemetry.resetForTest();
        provider = SdkTracerProvider.builder().addSpanProcessor(SimpleSpanProcessor.create(exporter)).build();
        OpenTelemetrySdk.builder().setTracerProvider(provider).buildAndRegisterGlobal();
        outbox = new Outbox(db, new ObjectMapper(), rabbit, 2);
        ReflectionTestUtils.setField(outbox, "enabled", true);
    }
    @AfterEach void cleanup() { provider.close(); GlobalOpenTelemetry.resetForTest(); }

    void rows(String... parents) throws Exception {
        int[] index = {0};
        when(db.query(anyString(), ArgumentMatchers.<RowMapper<?>>notNull(), any(Object.class))).thenAnswer(call -> {
            if (index[0] == parents.length) return List.of();
            var resultSet = mock(ResultSet.class);
            when(resultSet.getObject(1, UUID.class)).thenReturn(UUID.randomUUID());
            when(resultSet.getString(2)).thenReturn("exchange");
            when(resultSet.getString(3)).thenReturn("route");
            when(resultSet.getString(4)).thenReturn("{\"eventId\":\""+event+"\",\"deliveryId\":\""+delivery+"\"}");
            when(resultSet.getString(5)).thenReturn(parents[index[0]++]);
            return List.of(((RowMapper<?>) call.getArgument(1)).mapRow(resultSet, 0));
        });
    }

    void confirm(boolean ack) {
        doAnswer(call -> {
            observedTraces.add(Span.current().getSpanContext().getTraceId());
            ((CorrelationData) call.getArgument(3)).getFuture().complete(new CorrelationData.Confirm(ack, null));
            return null;
        }).when(rabbit).send(anyString(), anyString(), any(Message.class), any(CorrelationData.class));
    }

    @Test void eachPublishedRowRestoresItsOwnParentAndScope() throws Exception {
        rows("00-11111111111111111111111111111111-2222222222222222-01",
             "00-33333333333333333333333333333333-4444444444444444-01");
        confirm(true);
        var scheduler = GlobalOpenTelemetry.getTracer("test").spanBuilder("scheduler").startSpan();
        try (var scope = scheduler.makeCurrent()) {
            outbox.publishPending();
            assertEquals(scheduler.getSpanContext(), Span.current().getSpanContext());
        } finally { scheduler.end(); }
        assertEquals(List.of("11111111111111111111111111111111", "33333333333333333333333333333333"), observedTraces);
        var workers = exporter.getFinishedSpanItems().stream().filter(span -> span.getName().equals("outbox.process")).toList();
        assertEquals(2, workers.size());
        for (var worker : workers) {
            assertEquals(event.toString(), worker.getAttributes().get(AttributeKey.stringKey("barb_relay.event.id")));
            assertEquals(delivery.toString(), worker.getAttributes().get(AttributeKey.stringKey("barb_relay.delivery.id")));
        }
        assertFalse(Span.current().getSpanContext().isValid());
    }

    @Test void oldRowsWithoutContextStillPublish() throws Exception {
        rows((String) null);
        confirm(true);
        outbox.publishPending();
        assertEquals(1, observedTraces.size());
        assertFalse(exporter.getFinishedSpanItems().getFirst().getParentSpanContext().isValid());
    }

    @Test void nackEndsSpanEvenWhenFailureBookkeepingThrows() throws Exception {
        rows("invalid");
        confirm(false);
        when(db.update(startsWith("UPDATE "), any(Object[].class))).thenThrow(new IllegalStateException("database down"));
        assertThrows(IllegalStateException.class, () -> outbox.publishPending());
        assertEquals(StatusCode.ERROR, exporter.getFinishedSpanItems().getFirst().getStatus().getStatusCode());
        assertFalse(Span.current().getSpanContext().isValid());
    }

    @Test void confirmationTimeoutEndsSpanAndRestoresScope() throws Exception {
        rows("00-11111111111111111111111111111111-2222222222222222-01");
        // Intentionally leave the actual correlation future incomplete: bounded five-second wait.
        outbox.publishPending();
        var worker = exporter.getFinishedSpanItems().getFirst();
        assertEquals(StatusCode.ERROR, worker.getStatus().getStatusCode());
        assertEquals("java.util.concurrent.TimeoutException", worker.getAttributes().get(
                AttributeKey.stringKey("error.type")));
        assertFalse(Span.current().getSpanContext().isValid());
        verify(db).update(contains("available_at = now() + interval '2 seconds'"),
                eq("TimeoutException"), any(UUID.class), any(UUID.class));
    }

    @Test void enqueuePersistsActiveContextWithPayload() {
        var parent = GlobalOpenTelemetry.getTracer("test").spanBuilder("accept").startSpan();
        try (var scope = parent.makeCurrent()) {
            var saved = TraceContext.capture();
            outbox.enqueue(UUID.randomUUID(), delivery, "exchange", "route", Map.of("eventId", event));
            var args = mockingDetails(db).getInvocations().iterator().next().getArguments();
            assertTrue(args[0].toString().contains("traceparent, tracestate"));
            assertEquals(saved.traceparent(), args[6]);
            assertEquals(saved.tracestate(), args[7]);
        } finally { parent.end(); }
    }
}
