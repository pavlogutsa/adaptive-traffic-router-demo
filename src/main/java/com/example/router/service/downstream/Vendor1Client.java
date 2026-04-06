package com.example.router.service.downstream;

import com.example.router.model.ServiceType;
import com.example.router.model.VendorType;
import com.example.router.model.RoutingRequest;
import com.example.router.service.downstream.dto.DownstreamARequest;
import io.github.resilience4j.bulkhead.ThreadPoolBulkheadRegistry;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.github.resilience4j.timelimiter.TimeLimiterRegistry;
import java.util.concurrent.ScheduledExecutorService;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;

@Component
public class Vendor1Client extends DownstreamClientSupport implements DownstreamClient {
    private final WebClient webClient;

    public Vendor1Client(
        WebClient.Builder webClientBuilder,
        DownstreamProperties properties,
        DownstreamMetricsRegistry metricsRegistry,
        CircuitBreakerRegistry circuitBreakerRegistry,
        ThreadPoolBulkheadRegistry bulkheadRegistry,
        TimeLimiterRegistry timeLimiterRegistry,
        ScheduledExecutorService timeLimiterScheduler
    ) {
        super(VendorType.V1, metricsRegistry, circuitBreakerRegistry, bulkheadRegistry, timeLimiterRegistry, timeLimiterScheduler);
        String baseUrl = properties.getVendors().get(VendorType.V1).getBaseUrl();
        this.webClient = webClientBuilder.baseUrl(baseUrl).build();
    }

    @Override
    public VendorType vendorType() {
        return VendorType.V1;
    }

    @Override
    public DownstreamResponse call(RoutingRequest request, ServiceType trafficClass) {
        DownstreamARequest payload = new DownstreamARequest(request.payload(), request.headers());
        return execute(trafficClass, webClient, payload);
    }
}
