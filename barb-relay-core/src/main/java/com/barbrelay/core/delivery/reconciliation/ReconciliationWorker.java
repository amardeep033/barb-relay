package com.barbrelay.core.delivery.reconciliation;

import org.slf4j.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class ReconciliationWorker {
    private static final Logger log = LoggerFactory.getLogger(ReconciliationWorker.class);
    private final ReconciliationService service;
    private final boolean enabled;

    public ReconciliationWorker(ReconciliationService service, @Value("${app.reconciliation.enabled:true}") boolean enabled) {
        this.service = service;
        this.enabled = enabled;
    }

    @Scheduled(scheduler = "reconciliationScheduler", initialDelayString = "${app.reconciliation.initial-delay-ms:60000}", fixedDelayString = "${app.reconciliation.poll-delay-ms:60000}")
    public void reconcile() {
        if (!enabled)
            return;

        try {
            // Bound each pass; reconcilePage applies even the final partial page evaluated in this condition.
            for (int page = 0; page < 5 && service.reconcilePage(); page++) {
            }
        } catch (RuntimeException error) {
            log.warn("Delivery status reconciliation failed; checkpoint retained ({})", error.getClass().getSimpleName());
        }
    }
}
