package com.barbrelay.delivery.delivery.persistence;

import java.util.List;
import tools.jackson.databind.ObjectMapper;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import static org.junit.jupiter.api.Assertions.*;

@Tag("integration")
@EnabledIfEnvironmentVariable(named = "RELAY_DB_TEST", matches = "true")
class CompletionPageDatabaseTest {
    @Test
    void completionPageLimitsDeliveriesAndPreservesAttemptOrder() throws Exception {
        var dataSource = new SingleConnectionDataSource(System.getenv("RELAY_DB_URL"), System.getenv("RELAY_DB_USER"), System.getenv().getOrDefault("RELAY_DB_PASSWORD", ""), true);
        new ResourceDatabasePopulator(new ClassPathResource("db/schema.sql")).execute(dataSource);
        var jdbc = new JdbcTemplate(dataSource);
        var connection = dataSource.getConnection();
        connection.setAutoCommit(false);
        try {
            // Pagination reads the global feed; isolate fixtures and restore prior rows on rollback.
            jdbc.execute("TRUNCATE barb_relay_delivery.deliveries CASCADE");
            var at = Instant.parse("2026-01-01T00:00:00Z");
            UUID[] ids = {new UUID(0, 1), new UUID(0, 2), new UUID(0, 3)};
            for (int deliveryIndex = 0; deliveryIndex < ids.length; deliveryIndex++) {
                jdbc.update("INSERT INTO barb_relay_delivery.deliveries(id,event_id,application_id,endpoint_id,command,status,is_final,finalized_at,completion_message_id,attempt_count,status_sequence,http_status) VALUES (?,?,?,?,?::jsonb,'SUCCEEDED',true,?,?,?,1,200)", ids[deliveryIndex], UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), "{}", Timestamp.from(at), UUID.randomUUID(), 2);
                jdbc.update("INSERT INTO barb_relay_delivery.delivery_attempts(delivery_id,attempt_number,http_status,started_at,completed_at) VALUES (?,1,503,?,?),(?,2,200,?,?)", ids[deliveryIndex], Timestamp.from(at), Timestamp.from(at), ids[deliveryIndex], Timestamp.from(at), Timestamp.from(at));
            }
            jdbc.update("UPDATE barb_relay_delivery.deliveries SET status_message_id=completion_message_id,updated_at=finalized_at,command='{\"maxAttempts\":3}'::jsonb WHERE id IN (?,?,?)", (Object[]) ids);
            var store = new DeliveryStore(jdbc, new ObjectMapper());
            var page = store.statusSnapshots(Instant.EPOCH, new UUID(0, 0), 2);
            assertEquals(2, page.size());
            assertEquals(ids[0], page.get(0).deliveryId());
            assertEquals(ids[1], page.get(1).deliveryId());
            assertEquals(List.of(1, 2), page.get(0).attempts().stream().map(attempt -> attempt.attemptNumber()).toList());
            page.forEach(statusMessage -> statusMessage.validate());
            var next = store.statusSnapshots(at, ids[1], 2);
            assertEquals(List.of(ids[2]), next.stream().map(statusMessage -> statusMessage.deliveryId()).toList());
        } finally {
            connection.rollback();
            dataSource.destroy();
        }
    }
}
