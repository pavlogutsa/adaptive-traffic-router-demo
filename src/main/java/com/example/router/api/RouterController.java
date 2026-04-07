package com.example.router.api;

import com.example.router.metrics.MetricTags;
import com.example.router.model.ServiceType;
import com.example.router.model.RoutingRequest;
import com.example.router.model.RoutingResponse;
import com.example.router.service.downstream.DownstreamService;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import jakarta.annotation.PostConstruct;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
public class RouterController {

    public static final String METRIC_ENDPOINT_DURATION = "endpoint_request_duration";

    private final DownstreamService downstreamService;
    private final MeterRegistry meterRegistry;

    private Timer timerA;
    private Timer timerB;

    @PostConstruct
    void init() {
        timerA = Timer.builder(METRIC_ENDPOINT_DURATION).tag(MetricTags.ENDPOINT, ServiceType.A.name()).register(meterRegistry);
        timerB = Timer.builder(METRIC_ENDPOINT_DURATION).tag(MetricTags.ENDPOINT, ServiceType.B.name()).register(meterRegistry);
    }

    @PostMapping("/route/a")
    public RoutingResponse routeA(@Valid @RequestBody RoutingRequest request) {
        return timerA.record(() -> new RoutingResponse(downstreamService.route(ServiceType.A, request)));
    }

    @PostMapping("/route/b")
    public RoutingResponse routeB(@Valid @RequestBody RoutingRequest request) {
        return timerB.record(() -> new RoutingResponse(downstreamService.route(ServiceType.B, request)));
    }
}
