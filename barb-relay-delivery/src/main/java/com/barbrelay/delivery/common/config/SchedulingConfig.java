package com.barbrelay.delivery.common.config;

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
        return scheduler("barb-relay-delivery-outbox-");
    }

    @Bean
    ThreadPoolTaskScheduler metricsScheduler() {
        return scheduler("barb-relay-delivery-metrics-");
    }

    @Bean
    ThreadPoolTaskScheduler lifecycleScheduler() {
        return scheduler("barb-relay-delivery-lifecycle-");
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
