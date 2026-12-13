package com.barbrelay.contracts.telemetry;

import io.opentelemetry.api.GlobalOpenTelemetry;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanContext;
import io.opentelemetry.api.trace.TraceFlags;
import io.opentelemetry.api.trace.TraceState;
import io.opentelemetry.sdk.OpenTelemetrySdk;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;

class TraceContextTest {
    private final InMemorySpanExporter exporter = InMemorySpanExporter.create();
    private SdkTracerProvider provider;

    @BeforeEach void setup() {
        GlobalOpenTelemetry.resetForTest();
        provider = SdkTracerProvider.builder().addSpanProcessor(SimpleSpanProcessor.create(exporter)).build();
        OpenTelemetrySdk.builder().setTracerProvider(provider).buildAndRegisterGlobal();
    }

    @AfterEach void cleanup() {
        provider.close();
        GlobalOpenTelemetry.resetForTest();
    }

    @Test void savedContextRestoresEndedParentAndTraceState() {
        var parent = SpanContext.createFromRemoteParent("11111111111111111111111111111111",
                "2222222222222222", TraceFlags.getSampled(), TraceState.builder().put("demo", "state").build());
        TraceContext.Saved saved;
        try (var scope = Span.wrap(parent).makeCurrent()) { saved = TraceContext.capture(); }
        assertEquals("00-11111111111111111111111111111111-2222222222222222-01", saved.traceparent());
        assertEquals("demo=state", saved.tracestate());
        var worker = TraceContext.startOutbox(saved.traceparent(), saved.tracestate());
        worker.end();
        var data = exporter.getFinishedSpanItems().getFirst();
        assertEquals(parent.getTraceId(), data.getTraceId());
        assertEquals(parent.getSpanId(), data.getParentSpanId());
        assertNotEquals(parent.getSpanId(), data.getSpanId());
        assertEquals("state", data.getSpanContext().getTraceState().get("demo"));
    }

    @Test void mixedRowsDoNotInheritSchedulerOrLeakIntoNextRow() {
        var scheduler = GlobalOpenTelemetry.getTracer("test").spanBuilder("scheduler").startSpan();
        try (var schedulerScope = scheduler.makeCurrent()) {
            for (String trace : new String[] {"11111111111111111111111111111111", "33333333333333333333333333333333"}) {
                var worker = TraceContext.startOutbox("00-" + trace + "-2222222222222222-01", null);
                try (var scope = worker.makeCurrent()) {
                    assertEquals(trace, Span.current().getSpanContext().getTraceId());
                } finally { worker.end(); }
                assertEquals(scheduler.getSpanContext(), Span.current().getSpanContext());
            }
        } finally { scheduler.end(); }
        assertFalse(Span.current().getSpanContext().isValid());
    }

    @Test void missingAndMalformedContextStartRootsInsteadOfJoiningCurrentTrace() {
        var unrelated = GlobalOpenTelemetry.getTracer("test").spanBuilder("unrelated").startSpan();
        try (var scope = unrelated.makeCurrent()) {
            for (String value : new String[] {null, "invalid", "00-00000000000000000000000000000000-2222222222222222-01"}) {
                var worker = TraceContext.startOutbox(value, "broken state");
                assertNotEquals(unrelated.getSpanContext().getTraceId(), worker.getSpanContext().getTraceId());
                worker.end();
            }
        } finally { unrelated.end(); }
        for (var span : exporter.getFinishedSpanItems()) assertFalse(span.getParentSpanContext().isValid());
    }

    @Test void noContextCanBeCapturedWithoutInventingPropagationMetadata() {
        assertNull(TraceContext.capture().traceparent());
        assertNull(TraceContext.capture().tracestate());
    }
}
