package com.barbrelay.delivery.common.telemetry;

import com.barbrelay.contracts.messaging.RabbitMqTopology;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** A cached database-wide observation, not a sum of per-instance backlogs. */
@Component
public class OutboxAgeMetrics {
    private static final Logger log = LoggerFactory.getLogger(OutboxAgeMetrics.class);
    private static final String QUERY = """
            SELECT COALESCE(GREATEST(EXTRACT(EPOCH FROM (CURRENT_TIMESTAMP - MIN(created_at))), 0), 0)::double precision
            FROM barb_relay_delivery.outbox_messages
            WHERE published_at IS NULL AND exchange_name = ? AND routing_key IN (?, ?)
            """;
    private final JdbcTemplate db;
    private volatile double age = Double.NaN;

    public OutboxAgeMetrics(JdbcTemplate db, MeterRegistry meters) {
        this.db = db;
        Gauge.builder("barb_relay.completion_outbox.oldest_unpublished_age", this, metrics -> metrics.age)
                .description("Age of oldest unpublished delivery status message; NaN when refresh is unavailable")
                .baseUnit("seconds").register(meters);
    }

    @Scheduled(scheduler = "metricsScheduler", fixedDelayString = "${app.telemetry.outbox-refresh-ms:5000}")
    public void refresh() {
        try {
            Double observed = db.queryForObject(QUERY, Double.class,
                    RabbitMqTopology.STATUS_EXCHANGE, RabbitMqTopology.DELIVERY_COMPLETED_KEY, RabbitMqTopology.DELIVERY_STATUS_UPDATED_KEY);
            age = observed == null ? Double.NaN : observed;
        } catch (RuntimeException ex) {
            age = Double.NaN;
            log.warn("Outbox age refresh unavailable ({})", ex.getClass().getSimpleName());
        }
    }
}
