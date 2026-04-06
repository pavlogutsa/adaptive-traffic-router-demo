package com.example.router.service.downstream;

import com.example.router.metrics.MetricTags;
import com.example.router.model.RoutingResult;
import com.example.router.model.ServiceType;
import com.example.router.model.RoutingRequest;
import com.example.router.ratelimit.FixedRateLimiterService;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class DownstreamService {

    static final String METRIC_ROUTER_REQUEST = "router_request_total";

    private final DownstreamClientRouter downstreamClientRouter;
    private final FixedRateLimiterService rateLimiterService;
    private final MeterRegistry meterRegistry;

    public DownstreamResponse route(ServiceType trafficClass, RoutingRequest request) {
        if (!rateLimiterService.tryConsume(request.vendor(), trafficClass)) {
            recordOutcome(trafficClass, RoutingResult.RATE_LIMITED);
            return new DownstreamResponse(RoutingResult.RATE_LIMITED, Map.<String, Object>of("error", "Rate limited"));
        }
        DownstreamResponse response = downstreamClientRouter.clientFor(request.vendor()).call(request, trafficClass);
        recordOutcome(trafficClass, response.getRoutingResult());
        return response;
    }

    private void recordOutcome(ServiceType trafficClass, RoutingResult result) {
        meterRegistry.counter(
                METRIC_ROUTER_REQUEST,
                MetricTags.ENDPOINT, trafficClass.name(),
                MetricTags.OUTCOME,  result.name()
        ).increment();
    }
}
