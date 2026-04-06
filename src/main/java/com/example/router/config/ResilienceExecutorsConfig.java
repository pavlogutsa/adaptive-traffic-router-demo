package com.example.router.config;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class ResilienceExecutorsConfig {
    @Bean(destroyMethod = "shutdown")
    public ScheduledExecutorService timeLimiterScheduler() {
        // Sized to match peak concurrent bulkhead capacity across all four instances
        // (v1-A:24 + v2-A:48 + v1-B:6 + v2-B:12 = 90). 16 threads keeps the cancel-task queue
        // near-empty even during a full downstream outage, preventing late timeout enforcement.
        return Executors.newScheduledThreadPool(16);
    }
}
