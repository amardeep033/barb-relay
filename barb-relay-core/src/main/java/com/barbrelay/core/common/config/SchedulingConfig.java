package com.barbrelay.core.common.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

/** Isolates blocking background work so unrelated schedules retain their own execution capacity. */
@Configuration
@EnableScheduling
public class SchedulingConfig {
    @Bean
    ThreadPoolTaskScheduler outboxScheduler() {
        return scheduler("barb-relay-core-outbox-");
    }

    @Bean
    ThreadPoolTaskScheduler reconciliationScheduler() {
        return scheduler("barb-relay-core-reconciliation-");
    }

    @Bean
    ThreadPoolTaskScheduler metricsScheduler() {
        return scheduler("barb-relay-core-metrics-");
    }

    private static ThreadPoolTaskScheduler scheduler(String threadNamePrefix) {
        var scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(1);
        scheduler.setThreadNamePrefix(threadNamePrefix);
        scheduler.setWaitForTasksToCompleteOnShutdown(true);
        scheduler.setAwaitTerminationSeconds(10);
        return scheduler;
    }
}
