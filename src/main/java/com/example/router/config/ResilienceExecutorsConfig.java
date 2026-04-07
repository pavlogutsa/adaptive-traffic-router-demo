package com.example.router.config;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class ResilienceExecutorsConfig {
    @Bean(destroyMethod = "shutdown")
    public ScheduledExecutorService timeLimiterScheduler() {
        // Sized to match peak concurrent bulkhead capacity across both vendor instances
        // (v1:30 + v2:60 = 90). 16 threads keeps the cancel-task queue
        // near-empty even during a full downstream outage, preventing late timeout enforcement.
        return Executors.newScheduledThreadPool(16);
    }
}
