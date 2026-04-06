package com.example.router.service.downstream;

import com.example.router.model.RoutingRequest;
import com.example.router.model.RoutingResult;
import com.example.router.model.ServiceType;
import com.example.router.model.VendorType;
import com.example.router.ratelimit.FixedRateLimiterService;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class DownstreamServiceTest {

    @Mock
    private DownstreamClientRouter downstreamClientRouter;

    @Mock
    private FixedRateLimiterService rateLimiterService;

    @Mock
    private DownstreamClient downstreamClient;

    @Spy
    private SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry();

    @InjectMocks
    private DownstreamService downstreamService;

    @Test
    void route_rateLimited_returnsRateLimitedResponse() {
        RoutingRequest request = new RoutingRequest(VendorType.V1, Map.of("k", "v"), Map.of());
        when(rateLimiterService.tryConsume(VendorType.V1, ServiceType.A)).thenReturn(false);

        var response = downstreamService.route(ServiceType.A, request);

        assertThat(response.getRoutingResult()).isEqualTo(RoutingResult.RATE_LIMITED);
        assertThat(response.getResponseBody()).containsEntry("error", "Rate limited");
        verify(rateLimiterService).tryConsume(VendorType.V1, ServiceType.A);
    }

    @Test
    void route_allowed_callsClientAndReturnsResponse() {
        RoutingRequest request = new RoutingRequest(VendorType.V2, Map.of("k", "v"), Map.of());
        when(rateLimiterService.tryConsume(VendorType.V2, ServiceType.B)).thenReturn(true);
        when(downstreamClientRouter.clientFor(VendorType.V2)).thenReturn(downstreamClient);
        var expectedResponse = new DownstreamResponse(RoutingResult.OK, Map.of("message", "ok"));
        when(downstreamClient.call(request, ServiceType.B)).thenReturn(expectedResponse);

        var response = downstreamService.route(ServiceType.B, request);

        assertThat(response).isEqualTo(expectedResponse);
        verify(downstreamClient).call(request, ServiceType.B);
    }

    @Test
    void route_passesCorrectTrafficClass() {
        RoutingRequest request = new RoutingRequest(VendorType.V1, Map.of(), Map.of());
        when(rateLimiterService.tryConsume(VendorType.V1, ServiceType.A)).thenReturn(true);
        when(downstreamClientRouter.clientFor(VendorType.V1)).thenReturn(downstreamClient);
        when(downstreamClient.call(any(), eq(ServiceType.A))).thenReturn(
            new DownstreamResponse(RoutingResult.OK, Map.of()));

        downstreamService.route(ServiceType.A, request);

        verify(downstreamClient).call(request, ServiceType.A);
    }

    @Test
    void route_rateLimited_recordsRateLimitedOutcomeMetric() {
        RoutingRequest request = new RoutingRequest(VendorType.V1, Map.of(), Map.of());
        when(rateLimiterService.tryConsume(VendorType.V1, ServiceType.A)).thenReturn(false);

        downstreamService.route(ServiceType.A, request);

        double count = meterRegistry.counter(
                DownstreamService.METRIC_ROUTER_REQUEST,
                "endpoint", "A",
                "outcome", "RATE_LIMITED"
        ).count();
        assertThat(count).isEqualTo(1.0);
    }

    @Test
    void route_ok_recordsOkOutcomeMetric() {
        RoutingRequest request = new RoutingRequest(VendorType.V1, Map.of(), Map.of());
        when(rateLimiterService.tryConsume(VendorType.V1, ServiceType.A)).thenReturn(true);
        when(downstreamClientRouter.clientFor(VendorType.V1)).thenReturn(downstreamClient);
        when(downstreamClient.call(any(), any())).thenReturn(
                new DownstreamResponse(RoutingResult.OK, Map.of()));

        downstreamService.route(ServiceType.A, request);

        double count = meterRegistry.counter(
                DownstreamService.METRIC_ROUTER_REQUEST,
                "endpoint", "A",
                "outcome", "OK"
        ).count();
        assertThat(count).isEqualTo(1.0);
    }

    @Test
    void route_circuitBreakerOpen_recordsCircuitBreakerOpenMetric() {
        RoutingRequest request = new RoutingRequest(VendorType.V2, Map.of(), Map.of());
        when(rateLimiterService.tryConsume(VendorType.V2, ServiceType.B)).thenReturn(true);
        when(downstreamClientRouter.clientFor(VendorType.V2)).thenReturn(downstreamClient);
        when(downstreamClient.call(any(), any())).thenReturn(
                new DownstreamResponse(RoutingResult.CIRCUIT_BREAKER_OPEN, Map.of()));

        downstreamService.route(ServiceType.B, request);

        double count = meterRegistry.counter(
                DownstreamService.METRIC_ROUTER_REQUEST,
                "endpoint", "B",
                "outcome", "CIRCUIT_BREAKER_OPEN"
        ).count();
        assertThat(count).isEqualTo(1.0);
    }
}
