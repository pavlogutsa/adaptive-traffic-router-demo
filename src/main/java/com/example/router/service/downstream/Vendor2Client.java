package com.example.router.service.downstream;

import com.example.router.model.VendorType;
import io.github.resilience4j.bulkhead.ThreadPoolBulkheadRegistry;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.github.resilience4j.timelimiter.TimeLimiterRegistry;
import java.util.concurrent.ScheduledExecutorService;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;

@Component
public class Vendor2Client extends VendorDownstreamClient {
    public Vendor2Client(
        WebClient.Builder webClientBuilder,
        DownstreamProperties properties,
        DownstreamMetricsRegistry metricsRegistry,
        CircuitBreakerRegistry circuitBreakerRegistry,
        ThreadPoolBulkheadRegistry bulkheadRegistry,
        TimeLimiterRegistry timeLimiterRegistry,
        ScheduledExecutorService timeLimiterScheduler
    ) {
        super(
            VendorType.V2,
            webClientBuilder,
            properties,
            metricsRegistry,
            circuitBreakerRegistry,
            bulkheadRegistry,
            timeLimiterRegistry,
            timeLimiterScheduler
        );
    }
}
