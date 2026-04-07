package com.example.router.service.downstream;

import com.example.router.model.RoutingRequest;
import com.example.router.model.ServiceType;
import com.example.router.model.VendorType;
import com.example.router.service.downstream.dto.DownstreamRequestPayload;
import io.github.resilience4j.bulkhead.ThreadPoolBulkheadRegistry;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.github.resilience4j.timelimiter.TimeLimiterRegistry;
import java.util.concurrent.ScheduledExecutorService;
import org.springframework.web.reactive.function.client.WebClient;

abstract class VendorDownstreamClient extends DownstreamClientSupport implements DownstreamClient {
    private final VendorType vendorType;
    private final WebClient webClient;

    protected VendorDownstreamClient(
        VendorType vendorType,
        WebClient.Builder webClientBuilder,
        DownstreamProperties properties,
        DownstreamMetricsRegistry metricsRegistry,
        CircuitBreakerRegistry circuitBreakerRegistry,
        ThreadPoolBulkheadRegistry bulkheadRegistry,
        TimeLimiterRegistry timeLimiterRegistry,
        ScheduledExecutorService timeLimiterScheduler
    ) {
        super(vendorType, metricsRegistry, circuitBreakerRegistry, bulkheadRegistry, timeLimiterRegistry, timeLimiterScheduler);
        this.vendorType = vendorType;
        this.webClient = webClientBuilder.baseUrl(properties.vendor(vendorType).baseUrl()).build();
    }

    @Override
    public VendorType vendorType() {
        return vendorType;
    }

    @Override
    public DownstreamResponse call(RoutingRequest request, ServiceType trafficClass) {
        DownstreamRequestPayload payload = new DownstreamRequestPayload(request.payload(), request.headers());
        return execute(trafficClass, webClient, payload);
    }
}
