package com.barbrelay.core.common.telemetry;

import com.barbrelay.contracts.messaging.RabbitMqTopology;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class OutboxAgeMetricsTest {
    @Test void refreshFailureIsUnavailableThenRecoversToRealEmptyValue() {
        var db = mock(JdbcTemplate.class);
        var meters = new SimpleMeterRegistry();
        try {
            var metrics = new OutboxAgeMetrics(db, meters);
            var gauge = meters.get("barb_relay.dispatch_outbox.oldest_unpublished_age").gauge();
            assertTrue(Double.isNaN(gauge.value()));
            when(db.queryForObject(anyString(), eq(Double.class), eq(RabbitMqTopology.DELIVERY_EXCHANGE),
                    eq(RabbitMqTopology.DELIVERY_REQUESTED_KEY))).thenReturn(20.0)
                    .thenThrow(new IllegalStateException("database offline")).thenReturn(0.0);
            metrics.refresh(); assertEquals(20.0, gauge.value());
            metrics.refresh(); assertTrue(Double.isNaN(gauge.value()));
            metrics.refresh(); assertEquals(0.0, gauge.value());
            assertTrue(gauge.getId().getTags().isEmpty());
        } finally { meters.close(); }
    }
}
