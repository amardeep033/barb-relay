package com.barbrelay.core.delivery.reconciliation;

import com.barbrelay.core.delivery.client.DeliveryCompletionClient;
import com.barbrelay.core.delivery.messaging.StatusUpdateService;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import com.barbrelay.contracts.messaging.DeliveryStatusMessage;
import java.util.List;

@Service
public class ReconciliationService {
    private final JdbcTemplate db;
    private final DeliveryCompletionClient client;
    private final StatusUpdateService updates;
    private final int batchSize;
    private final TransactionTemplate transactions;

    private record Cursor(Instant at, UUID id) {
    }

    public ReconciliationService(JdbcTemplate db, DeliveryCompletionClient client, StatusUpdateService updates,
            @Value("${app.reconciliation.batch-size:20}") int batch_size,
            PlatformTransactionManager transactionManager) {
        if (batch_size < 1 || batch_size > 20)
            throw new IllegalArgumentException("Invalid reconciliation batch size");
        this.db = db;
        this.client = client;
        this.updates = updates;
        this.batchSize = batch_size;
        this.transactions = new TransactionTemplate(transactionManager);
        this.transactions.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.transactions.setTimeout(10);
    }

    /** Fetches outside a transaction, then atomically applies a page only if its checkpoint is still current. */
    @Transactional(propagation = Propagation.NEVER)
    public boolean reconcilePage() {
        // Complete the read transaction too: an empty outer synchronization can otherwise retain a JDBC connection.
        var cursors = transactions.execute(transaction -> readCursor(false));
        if (cursors.isEmpty())
            return false;
        var expected = cursors.getFirst();
        var messages = client.fetch(expected.at(), expected.id(), batchSize);
        return transactions.execute(transaction -> applyPage(expected, messages));
    }

    private List<Cursor> readCursor(boolean lock) {
        return db.query(
                "SELECT finalized_at,delivery_id FROM barb_relay_core.reconciliation_cursors WHERE name='barb-relay-delivery-status'"
                        + (lock ? " FOR UPDATE SKIP LOCKED" : ""),
                (resultSet, rowNumber) -> new Cursor(resultSet.getTimestamp(1).toInstant(), resultSet.getObject(2, UUID.class)));
    }

    private boolean applyPage(Cursor expected, List<DeliveryStatusMessage> messages) {
        var cursors = readCursor(true);
        // Concurrent read-only fetches are safe; only the unchanged checkpoint may commit its page.
        if (cursors.isEmpty() || !cursors.getFirst().equals(expected))
            return false;
        var cursor = expected;

        for (var message : messages) {
            message.validate();

            // Enforce the feed ordering, including the delivery-ID tie-breaker, before advancing the cursor.
            int comparison = message.updatedAt().compareTo(cursor.at());
            if (comparison < 0 || comparison == 0 && message.deliveryId().toString().compareTo(cursor.id().toString()) <= 0)
                throw new IllegalArgumentException("Completion feed is not strictly ordered");

            updates.apply(message);

            cursor = new Cursor(message.updatedAt(), message.deliveryId());
        }

        // Rollback retains the prior checkpoint together with the prior projection state.
        if (!messages.isEmpty())
            db.update(
                    "UPDATE barb_relay_core.reconciliation_cursors SET finalized_at=?,delivery_id=?,updated_at=now() WHERE name='barb-relay-delivery-status'",
                    Timestamp.from(cursor.at()), cursor.id());

        return messages.size() == batchSize;
    }
}
