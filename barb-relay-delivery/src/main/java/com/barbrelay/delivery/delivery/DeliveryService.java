package com.barbrelay.delivery.delivery;

import com.barbrelay.contracts.messaging.DeliveryCommand;
import com.barbrelay.contracts.messaging.DeliveryCancellationCommand;
import org.springframework.scheduling.annotation.Scheduled;
import com.barbrelay.contracts.messaging.DeliveryStates;

import com.barbrelay.contracts.telemetry.TraceContext;
import com.barbrelay.contracts.messaging.RabbitMqTopology;
import com.barbrelay.delivery.delivery.client.WebhookSender;
import com.barbrelay.delivery.delivery.dto.WebhookResult;
import com.barbrelay.delivery.delivery.outbox.Outbox;
import com.barbrelay.delivery.delivery.persistence.DeliveryStore;
import com.barbrelay.delivery.endpoint.EndpointGates;
import com.barbrelay.delivery.endpoint.EndpointRateLimiter;
import com.barbrelay.delivery.endpoint.EndpointCircuitBreaker;
import com.barbrelay.delivery.endpoint.CircuitOpenDeferredException;
import com.barbrelay.delivery.endpoint.ConcurrencyLimitDeferredException;
import com.barbrelay.delivery.endpoint.RateLimitDeferredException;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import java.time.Instant;
import java.util.UUID;
import com.barbrelay.delivery.delivery.dto.DeliveryRecord;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Claims work durably, performs external I/O without a transaction, then commits its outcome atomically. */
@Service
public class DeliveryService {
    private static final Logger log = LoggerFactory.getLogger(DeliveryService.class);
    private final MeterRegistry meters;
    private final DeliveryStore store;
    private final WebhookSender sender;
    private final EndpointGates gates;
    private final EndpointRateLimiter rateLimiter;
    private final EndpointCircuitBreaker circuitBreaker;
    private final Outbox outbox;
    private final long retryDelay;
    private final long claimLeaseMs;
    private final TransactionTemplate transactions;

    public DeliveryService(
            DeliveryStore store,
            WebhookSender sender,
            EndpointGates gates,
            EndpointRateLimiter rateLimiter,
            EndpointCircuitBreaker circuitBreaker,
            Outbox outbox,
            @Value("${app.retry-delay-ms:30000}") long retryDelay,
            @Value("${app.delivery.claim-lease-ms:120000}") long claimLeaseMs,
            PlatformTransactionManager transactionManager, MeterRegistry meters) {
        this.meters = meters;
        meters.counter("barb_relay.delivery.finalized", "outcome", "success");
        meters.counter("barb_relay.delivery.finalized", "outcome", "dead");
        meters.counter("barb_relay.delivery.finalized", "outcome", "cancelled");
        this.store = store;
        this.sender = sender;
        this.gates = gates;
        this.rateLimiter = rateLimiter;
        this.circuitBreaker = circuitBreaker;
        this.outbox = outbox;
        this.retryDelay = retryDelay;
        if (claimLeaseMs < 90000)
            throw new IllegalArgumentException("Delivery claim lease must allow the maximum 60-second webhook deadline plus margin");
        this.claimLeaseMs = claimLeaseMs;
        this.transactions = new TransactionTemplate(transactionManager);
        this.transactions.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.transactions.setTimeout(10);
    }

    // Reject ambient transactions so callers cannot retain database resources across external I/O.
    @Transactional(propagation = Propagation.NEVER)
    public boolean process(DeliveryCommand incoming) {
        incoming.validate();
        TraceContext.delivery(incoming.eventId(), incoming.deliveryId());
        TraceContext.scope(incoming.applicationId(), incoming.endpointId());
        var claimed = transactions.execute(transaction -> claim(incoming));
        if (claimed.token() == null)
            return claimed.delivery().status().equals(DeliveryStates.DEAD);

        var snapshot = claimed.delivery().command();
        int attempt = claimed.delivery().attempts() + 1;
        try {
            var result = execute(snapshot, attempt);
            return transactions.execute(transaction -> finish(incoming, claimed, result));
        } catch (RuntimeException failure) {
            // Release only failures known to precede HTTP. Unknown side effects retain the recovery lease.
            if (failure instanceof RateLimitDeferredException || failure instanceof ConcurrencyLimitDeferredException
                    || failure instanceof CircuitOpenDeferredException) {
                try {
                    transactions.executeWithoutResult(transaction -> store.releaseClaim(snapshot.deliveryId(), claimed.token()));
                } catch (RuntimeException releaseFailure) {
                    failure.addSuppressed(releaseFailure);
                }
            }
            throw failure;
        }
    }

    private Claimed claim(DeliveryCommand incoming) {
        // Serialize duplicate commands for the same delivery across workers and instances.
        var delivery = store.lock(incoming);

        var snapshot = delivery.command();

        // A reused delivery ID must retain the accepted event and destination identity.
        if (!snapshot.eventId().equals(incoming.eventId())
                || !snapshot.applicationId().equals(incoming.applicationId())
                || !snapshot.endpointId().equals(incoming.endpointId()))
            throw new IllegalArgumentException("Conflicting delivery identity");

        if (DeliveryStates.terminal(delivery.status())) {
            store.processed(incoming.messageId(), incoming.deliveryId());
            return new Claimed(delivery, null);
        }
        if (!store.activeClaim(delivery.id()) && finalizeControl(delivery)) {
            store.processed(incoming.messageId(), incoming.deliveryId());
            return new Claimed(new DeliveryRecord(delivery.id(), snapshot,
                    store.cancellationRequested(delivery.id()) ? DeliveryStates.CANCELLED : DeliveryStates.DEAD,
                    delivery.attempts(), delivery.sequence() + 1), null);
        }

        // Committed inbox and attempt state prevent redelivery from repeating an already recorded attempt.
        if (store.seen(incoming.messageId())
                || delivery.status().equals(DeliveryStates.SUCCEEDED)
                || delivery.status().equals(DeliveryStates.DEAD)
                || incoming.attemptNumber() <= delivery.attempts()) {
            store.processed(incoming.messageId(), incoming.deliveryId());

            return new Claimed(delivery, null);
        }

        int attempt = delivery.attempts() + 1;
        if (incoming.attemptNumber() != attempt)
            throw new IllegalArgumentException("Out-of-order attempt");

        UUID token = UUID.randomUUID();
        if (!store.claim(delivery.id(), token, claimLeaseMs))
            throw new DeliveryClaimDeferredException();
        return new Claimed(delivery, token);
    }

    private WebhookResult execute(DeliveryCommand snapshot, int attempt) {
        WebhookResult result;

        // Defer without spending an attempt when the shared endpoint concurrency limit is reached.
        try (var permit = gates.tryAcquire(
                snapshot.endpointId(),
                snapshot.concurrencyLimit())) {
            if (permit == null)
                throw new ConcurrencyLimitDeferredException();

            // Check circuit state before spending a rate-limit token.
            try (var circuitPermit = circuitBreaker.tryAcquire(snapshot.endpointId())) {
                if (circuitPermit == null)
                    throw new CircuitOpenDeferredException();

                if (!rateLimiter.tryAcquire(snapshot.endpointId(), snapshot.rateLimitPerSecond()))
                    throw new RateLimitDeferredException();

                try {
                    result = sender.send(snapshot, attempt);
                    if (result.cancellationPending())
                        permit.retainUntilExpiry();
                    circuitPermit.record(result);
                } catch (InterruptedException ex) {
                    permit.retainUntilExpiry();
                    circuitPermit.retainUntilExpiry();
                    throw ex;
                }
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Delivery interrupted", ex);
        }

        return result;
    }

    private boolean finish(DeliveryCommand incoming, Claimed claimed, WebhookResult result) {
        var delivery = store.lock(incoming);
        // The row lock fences finalization against concurrent reclaim; expiry alone never grants ownership.
        if (!store.ownsClaim(delivery.id(), claimed.token()))
            throw new DeliveryClaimDeferredException();
        var snapshot = delivery.command();
        int attempt = delivery.attempts() + 1;
        boolean cancelled = store.cancellationRequested(delivery.id());
        boolean expired = !result.succeeded() && store.expired(delivery.id());
        String status = cancelled ? DeliveryStates.CANCELLED : expired ? DeliveryStates.DEAD : result.succeeded() ? DeliveryStates.SUCCEEDED : result.retryable() && attempt < snapshot.maxAttempts() ? DeliveryStates.RETRY_SCHEDULED : DeliveryStates.DEAD;
        Instant nextAttempt = status.equals(DeliveryStates.RETRY_SCHEDULED) ? Instant.now().plusMillis(retryDelay) : null;

        store.result(delivery, attempt, status, result, nextAttempt);
        if (cancelled || expired) store.terminalReason(delivery.id(), cancelled ? DeliveryStates.USER_CANCELLED : DeliveryStates.DELIVERY_EXPIRED);

        // Commit the cumulative status snapshot alongside every HTTP result and any retry command.
        var update = store.statusSnapshot(delivery.id());
        update.validate();

        outbox.enqueue(
                update.messageId(),
                delivery.id(),
                RabbitMqTopology.STATUS_EXCHANGE,
                RabbitMqTopology.DELIVERY_STATUS_UPDATED_KEY,
                update);

        // Persist the next command with the attempt result; the retry queue supplies the delay after publication.
        if (status.equals(DeliveryStates.RETRY_SCHEDULED)) {
            var retry = snapshot.forAttempt(attempt + 1);
            outbox.enqueue(
                    retry.messageId(),
                    delivery.id(),
                    RabbitMqTopology.RETRY_EXCHANGE,
                    RabbitMqTopology.DELIVERY_RETRY_KEY,
                    retry);
        }

        store.processed(incoming.messageId(), incoming.deliveryId());
        store.releaseClaim(delivery.id(), claimed.token());
        if (DeliveryStates.terminal(status)) recordFinalization(status);
        return status.equals(DeliveryStates.DEAD);
    }
    /** Cancellation is durable even when it precedes dispatch or overlaps an active HTTP claim. */
    @Transactional(propagation = Propagation.NEVER)
    public void cancel(DeliveryCancellationCommand cancellation) {
        cancellation.validate();
        TraceContext.delivery(cancellation.delivery().eventId(), cancellation.delivery().deliveryId());
        TraceContext.scope(cancellation.delivery().applicationId(), cancellation.delivery().endpointId());
        transactions.executeWithoutResult(transaction -> {
            var snapshot = cancellation.delivery();
            var delivery = store.lock(snapshot);
            if (!delivery.command().eventId().equals(snapshot.eventId())
                    || !delivery.command().applicationId().equals(snapshot.applicationId())
                    || !delivery.command().endpointId().equals(snapshot.endpointId()))
                throw new IllegalArgumentException("Conflicting cancellation identity");
            if (!DeliveryStates.terminal(delivery.status())) {
                store.requestCancellation(delivery.id());
                if (!store.activeClaim(delivery.id())) finalizeControl(delivery);
            }
            store.processed(cancellation.messageId(), delivery.id());
        });
    }

    @Transactional(propagation = Propagation.NEVER)
    @Scheduled(scheduler = "lifecycleScheduler", fixedDelayString = "${app.delivery.expiration-poll-ms:10000}")
    public void finalizeExpired() {
        // Release the scan connection before independently finalizing each candidate.
        var candidates = transactions.execute(transaction -> store.lifecycleCandidates(100));
        for (var snapshot : candidates) {
            try {
                transactions.executeWithoutResult(transaction -> {
                    var delivery = store.lock(snapshot);
                    if (!DeliveryStates.terminal(delivery.status()) && !store.activeClaim(delivery.id()))
                        finalizeControl(delivery);
                });
            } catch (RuntimeException failure) {
                log.warn("Delivery lifecycle recovery failed: delivery_id={} error_type={}", snapshot.deliveryId(), failure.getClass().getSimpleName());
            }
        }
    }

    private boolean finalizeControl(DeliveryRecord delivery) {
        boolean cancelled = store.cancellationRequested(delivery.id());
        if (!cancelled && !store.expired(delivery.id())) return false;
        String status = cancelled ? DeliveryStates.CANCELLED : DeliveryStates.DEAD;
        store.finalizeWithoutAttempt(delivery, status, cancelled ? DeliveryStates.USER_CANCELLED : DeliveryStates.DELIVERY_EXPIRED);
        var completion = store.statusSnapshot(delivery.id());
        completion.validate();
        outbox.enqueue(completion.messageId(), delivery.id(), RabbitMqTopology.STATUS_EXCHANGE,
                RabbitMqTopology.DELIVERY_STATUS_UPDATED_KEY, completion);
        recordFinalization(status);
        return true;
    }

    private void recordFinalization(String status) {
        String outcome = status.equals(DeliveryStates.SUCCEEDED) ? "success" : status.equals(DeliveryStates.CANCELLED) ? "cancelled" : "dead";
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void afterCommit() {
                try {
                    meters.counter("barb_relay.delivery.finalized", "outcome", outcome).increment();
                } catch (RuntimeException failure) {
                    log.warn("Delivery finalization metric could not be recorded: error_type={}", failure.getClass().getSimpleName());
                }
            }
        });
    }

    private record Claimed(DeliveryRecord delivery, UUID token) {}
}
