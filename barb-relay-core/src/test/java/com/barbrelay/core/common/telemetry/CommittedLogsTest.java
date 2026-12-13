package com.barbrelay.core.common.telemetry;

import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanContext;
import io.opentelemetry.api.trace.TraceFlags;
import io.opentelemetry.api.trace.TraceState;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;
import static org.junit.jupiter.api.Assertions.*;

class CommittedLogsTest {
    private final TransactionTemplate transactions = new TransactionTemplate(new TestTransactionManager());

    @Test void commitRestoresOriginatingTraceWithoutCreatingAnotherSpan() {
        var calls = new AtomicInteger();
        var parent = Span.wrap(SpanContext.create("11111111111111111111111111111111", "2222222222222222",
                TraceFlags.getSampled(), TraceState.getDefault()));
        transactions.executeWithoutResult(transaction -> {
            try (var scope = parent.makeCurrent()) {
                CommittedLogs.afterCommit(() -> {
                    assertEquals(parent.getSpanContext(), Span.current().getSpanContext());
                    calls.incrementAndGet();
                });
            }
            assertEquals(0, calls.get());
        });
        assertEquals(1, calls.get());
        assertFalse(Span.current().getSpanContext().isValid());
    }

    @Test void rollbackAndNontransactionalCallsDoNotClaimCommittedSuccess() {
        var calls = new AtomicInteger();
        CommittedLogs.afterCommit(calls::incrementAndGet);
        transactions.executeWithoutResult(transaction -> {
            CommittedLogs.afterCommit(calls::incrementAndGet);
            transaction.setRollbackOnly();
        });
        assertEquals(0, calls.get());
    }

    @Test void diagnosticFailureDoesNotFailAnAlreadyCommittedOperation() {
        assertDoesNotThrow(() -> transactions.executeWithoutResult(transaction ->
                CommittedLogs.afterCommit(() -> { throw new IllegalStateException("Unavailable diagnostic sink"); })));
    }

    private static class TestTransactionManager extends AbstractPlatformTransactionManager {
        @Override protected Object doGetTransaction() { return new Object(); }
        @Override protected void doBegin(Object transaction, TransactionDefinition definition) {}
        @Override protected void doCommit(DefaultTransactionStatus status) {}
        @Override protected void doRollback(DefaultTransactionStatus status) {}
    }
}
