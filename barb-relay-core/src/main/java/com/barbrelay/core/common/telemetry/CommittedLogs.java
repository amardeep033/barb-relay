package com.barbrelay.core.common.telemetry;

import io.opentelemetry.context.Context;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Emits lifecycle messages only after the owning transaction commits. */
public final class CommittedLogs {
    private static final Logger log = LoggerFactory.getLogger(CommittedLogs.class);

    private CommittedLogs() {}

    public static void afterCommit(Runnable message) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()
                || !TransactionSynchronizationManager.isSynchronizationActive()) return;
        Context context = Context.current();
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void afterCommit() {
                try (var scope = context.makeCurrent()) {
                    message.run();
                } catch (RuntimeException failure) {
                    // A diagnostic failure must not turn a committed operation into a retry.
                    log.warn("Committed lifecycle log could not be emitted: error_type={}", failure.getClass().getSimpleName());
                }
            }
        });
    }
}
