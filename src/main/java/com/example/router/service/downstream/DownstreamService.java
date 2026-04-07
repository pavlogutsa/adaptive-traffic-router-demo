package com.example.router.service.downstream;

import com.example.router.metrics.MetricTags;
import com.example.router.model.RoutingResult;
import com.example.router.model.ServiceType;
import com.example.router.model.RoutingRequest;
import com.example.router.ratelimit.RateLimiterService;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class DownstreamService {

    static final String METRIC_ROUTER_REQUEST = "router_request_total";

    private final DownstreamClientRouter downstreamClientRouter;
    private final RateLimiterService rateLimiterService;
    private final MeterRegistry meterRegistry;

    public DownstreamResponse route(ServiceType trafficClass, RoutingRequest request) {
        if (!rateLimiterService.tryConsume(request.vendor())) {
            recordOutcome(trafficClass, request.vendor(), RoutingResult.RATE_LIMITED);
            return new DownstreamResponse(RoutingResult.RATE_LIMITED, Map.<String, Object>of("error", "Rate limited"));
        }
        DownstreamResponse response = downstreamClientRouter.clientFor(request.vendor()).call(request, trafficClass);
        recordOutcome(trafficClass, request.vendor(), response.getRoutingResult());
        return response;
    }

    private void recordOutcome(ServiceType trafficClass, com.example.router.model.VendorType vendor, RoutingResult result) {
        meterRegistry.counter(
                METRIC_ROUTER_REQUEST,
                MetricTags.ENDPOINT, trafficClass.name(),
                MetricTags.VENDOR, vendor.name(),
                MetricTags.OUTCOME,  result.name()
        ).increment();
    }
}
