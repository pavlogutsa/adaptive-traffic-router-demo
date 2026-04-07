package com.example.router.service.downstream;

import com.example.router.model.RoutingRequest;
import com.example.router.model.RoutingResult;
import com.example.router.model.ServiceType;
import com.example.router.model.VendorType;
import com.example.router.ratelimit.RateLimiterService;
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
    private RateLimiterService rateLimiterService;

    @Mock
    private DownstreamClient downstreamClient;

    @Spy
    private SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry();

    @InjectMocks
    private DownstreamService downstreamService;

    @Test
    void route_rateLimited_returnsRateLimitedResponse() {
        RoutingRequest request = new RoutingRequest(VendorType.V1, Map.of("k", "v"), Map.of());
        when(rateLimiterService.tryConsume(VendorType.V1)).thenReturn(false);

        var response = downstreamService.route(ServiceType.A, request);

        assertThat(response.getRoutingResult()).isEqualTo(RoutingResult.RATE_LIMITED);
        assertThat(response.getResponseBody()).containsEntry("error", "Rate limited");
        verify(rateLimiterService).tryConsume(VendorType.V1);
    }

    @Test
    void route_allowed_callsClientAndReturnsResponse() {
        RoutingRequest request = new RoutingRequest(VendorType.V2, Map.of("k", "v"), Map.of());
        when(rateLimiterService.tryConsume(VendorType.V2)).thenReturn(true);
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
        when(rateLimiterService.tryConsume(VendorType.V1)).thenReturn(true);
        when(downstreamClientRouter.clientFor(VendorType.V1)).thenReturn(downstreamClient);
        when(downstreamClient.call(any(), eq(ServiceType.A))).thenReturn(
            new DownstreamResponse(RoutingResult.OK, Map.of()));

        downstreamService.route(ServiceType.A, request);

        verify(downstreamClient).call(request, ServiceType.A);
    }

    @Test
    void route_rateLimited_recordsRateLimitedOutcomeMetric() {
        RoutingRequest request = new RoutingRequest(VendorType.V1, Map.of(), Map.of());
        when(rateLimiterService.tryConsume(VendorType.V1)).thenReturn(false);

        downstreamService.route(ServiceType.A, request);

        double count = meterRegistry.counter(
                DownstreamService.METRIC_ROUTER_REQUEST,
                "endpoint", "A",
                "vendor", "V1",
                "outcome", "RATE_LIMITED"
        ).count();
        assertThat(count).isEqualTo(1.0);
    }

    @Test
    void route_ok_recordsOkOutcomeMetric() {
        RoutingRequest request = new RoutingRequest(VendorType.V1, Map.of(), Map.of());
        when(rateLimiterService.tryConsume(VendorType.V1)).thenReturn(true);
        when(downstreamClientRouter.clientFor(VendorType.V1)).thenReturn(downstreamClient);
        when(downstreamClient.call(any(), any())).thenReturn(
                new DownstreamResponse(RoutingResult.OK, Map.of()));

        downstreamService.route(ServiceType.A, request);

        double count = meterRegistry.counter(
                DownstreamService.METRIC_ROUTER_REQUEST,
                "endpoint", "A",
                "vendor", "V1",
                "outcome", "OK"
        ).count();
        assertThat(count).isEqualTo(1.0);
    }

    @Test
    void route_circuitBreakerOpen_recordsCircuitBreakerOpenMetric() {
        RoutingRequest request = new RoutingRequest(VendorType.V2, Map.of(), Map.of());
        when(rateLimiterService.tryConsume(VendorType.V2)).thenReturn(true);
        when(downstreamClientRouter.clientFor(VendorType.V2)).thenReturn(downstreamClient);
        when(downstreamClient.call(any(), any())).thenReturn(
                new DownstreamResponse(RoutingResult.CIRCUIT_BREAKER_OPEN, Map.of()));

        downstreamService.route(ServiceType.B, request);

        double count = meterRegistry.counter(
                DownstreamService.METRIC_ROUTER_REQUEST,
                "endpoint", "B",
                "vendor", "V2",
                "outcome", "CIRCUIT_BREAKER_OPEN"
        ).count();
        assertThat(count).isEqualTo(1.0);
    }

    @Test
    void route_outcomeMetrics_supportForwardedVsShedTrafficAccounting() {
        RoutingRequest request = new RoutingRequest(VendorType.V1, Map.of(), Map.of());
        when(rateLimiterService.tryConsume(VendorType.V1)).thenReturn(false, true, true, true, true, true);
        when(downstreamClientRouter.clientFor(VendorType.V1)).thenReturn(downstreamClient);
        when(downstreamClient.call(any(), eq(ServiceType.A))).thenReturn(
            new DownstreamResponse(RoutingResult.OK, Map.of()),
            new DownstreamResponse(RoutingResult.VENDOR_TIMEOUT, Map.of()),
            new DownstreamResponse(RoutingResult.VENDOR_ERROR, Map.of()),
            new DownstreamResponse(RoutingResult.CIRCUIT_BREAKER_OPEN, Map.of()),
            new DownstreamResponse(RoutingResult.BULKHEAD_FULL, Map.of())
        );

        downstreamService.route(ServiceType.A, request);
        downstreamService.route(ServiceType.A, request);
        downstreamService.route(ServiceType.A, request);
        downstreamService.route(ServiceType.A, request);
        downstreamService.route(ServiceType.A, request);
        downstreamService.route(ServiceType.A, request);

        double incoming = outcomeCount("A", "RATE_LIMITED")
            + outcomeCount("A", "OK")
            + outcomeCount("A", "VENDOR_TIMEOUT")
            + outcomeCount("A", "VENDOR_ERROR")
            + outcomeCount("A", "CIRCUIT_BREAKER_OPEN")
            + outcomeCount("A", "BULKHEAD_FULL");
        double forwarded = outcomeCount("A", "OK")
            + outcomeCount("A", "VENDOR_TIMEOUT")
            + outcomeCount("A", "VENDOR_ERROR");
        double shed = outcomeCount("A", "RATE_LIMITED")
            + outcomeCount("A", "CIRCUIT_BREAKER_OPEN")
            + outcomeCount("A", "BULKHEAD_FULL");

        assertThat(incoming).isEqualTo(6.0);
        assertThat(forwarded).isEqualTo(3.0);
        assertThat(shed).isEqualTo(3.0);
    }

    @Test
    void route_outcomeMetrics_includeVendorTagForCausalityPanels() {
        RoutingRequest v1Request = new RoutingRequest(VendorType.V1, Map.of(), Map.of());
        RoutingRequest v2Request = new RoutingRequest(VendorType.V2, Map.of(), Map.of());
        when(rateLimiterService.tryConsume(VendorType.V1)).thenReturn(false);
        when(rateLimiterService.tryConsume(VendorType.V2)).thenReturn(true);
        when(downstreamClientRouter.clientFor(VendorType.V2)).thenReturn(downstreamClient);
        when(downstreamClient.call(v2Request, ServiceType.B)).thenReturn(
            new DownstreamResponse(RoutingResult.CIRCUIT_BREAKER_OPEN, Map.of())
        );

        downstreamService.route(ServiceType.A, v1Request);
        downstreamService.route(ServiceType.B, v2Request);

        assertThat(outcomeCount("A", "V1", "RATE_LIMITED")).isEqualTo(1.0);
        assertThat(outcomeCount("A", "V2", "RATE_LIMITED")).isZero();
        assertThat(outcomeCount("B", "V2", "CIRCUIT_BREAKER_OPEN")).isEqualTo(1.0);
        assertThat(outcomeCount("B", "V1", "CIRCUIT_BREAKER_OPEN")).isZero();
    }

    private double outcomeCount(String endpoint, String outcome) {
        return outcomeCount(endpoint, "V1", outcome);
    }

    private double outcomeCount(String endpoint, String vendor, String outcome) {
        return meterRegistry.counter(
            DownstreamService.METRIC_ROUTER_REQUEST,
            "endpoint", endpoint,
            "vendor", vendor,
            "outcome", outcome
        ).count();
    }
}
