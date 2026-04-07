package com.example.router.api;

import com.example.router.model.RoutingRequest;
import com.example.router.model.RoutingResult;
import com.example.router.model.ServiceType;
import com.example.router.service.downstream.DownstreamResponse;
import com.example.router.service.downstream.DownstreamService;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.http.MediaType;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class RouterControllerTest {

    private MockMvc mockMvc;
    private MeterRegistry meterRegistry;
    private DownstreamService downstreamService;

    private static final String VALID_BODY = """
        {"vendor":"V1","payload":{"user":"u"},"headers":{"source":"test"}}
        """;

    @BeforeEach
    void setUp() {
        meterRegistry = new SimpleMeterRegistry();
        downstreamService = mock(DownstreamService.class);
        RouterController controller = new RouterController(downstreamService, meterRegistry);
        ReflectionTestUtils.invokeMethod(controller, "init");
        mockMvc = MockMvcBuilders.standaloneSetup(controller)
            .setControllerAdvice(new GlobalExceptionHandler())
            .build();
    }

    @Test
    void routeA_validRequest_returns200AndResponseBody() throws Exception {
        when(downstreamService.route(eq(ServiceType.A), any(RoutingRequest.class)))
            .thenReturn(new DownstreamResponse(RoutingResult.OK, Map.of("message", "ok")));

        mockMvc.perform(post("/api/route/a")
                .contentType(MediaType.APPLICATION_JSON)
                .content(VALID_BODY))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.outcome").value("OK"))
            .andExpect(jsonPath("$.body.message").value("ok"));
    }

    @Test
    void routeB_validRequest_returns200AndResponseBody() throws Exception {
        when(downstreamService.route(eq(ServiceType.B), any(RoutingRequest.class)))
            .thenReturn(new DownstreamResponse(RoutingResult.OK, Map.of("x", 1)));

        mockMvc.perform(post("/api/route/b")
                .contentType(MediaType.APPLICATION_JSON)
                .content(VALID_BODY))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.outcome").value("OK"))
            .andExpect(jsonPath("$.body.x").value(1));
    }

    @Test
    void routeA_rateLimitedOutcome_returns200WithRateLimitedJson() throws Exception {
        when(downstreamService.route(eq(ServiceType.A), any(RoutingRequest.class)))
            .thenReturn(new DownstreamResponse(RoutingResult.RATE_LIMITED, Map.of("error", "Rate limited")));

        mockMvc.perform(post("/api/route/a")
                .contentType(MediaType.APPLICATION_JSON)
                .content(VALID_BODY))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.outcome").value("RATE_LIMITED"))
            .andExpect(jsonPath("$.body.error").value("Rate limited"));
    }

    @Test
    void routeA_vendorTimeoutOutcome_returns200WithVendorTimeoutJson() throws Exception {
        when(downstreamService.route(eq(ServiceType.A), any(RoutingRequest.class)))
            .thenReturn(new DownstreamResponse(RoutingResult.VENDOR_TIMEOUT, Map.of("error", "timeout")));

        mockMvc.perform(post("/api/route/a")
                .contentType(MediaType.APPLICATION_JSON)
                .content(VALID_BODY))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.outcome").value("VENDOR_TIMEOUT"));
    }

    @Test
    void routeA_vendorErrorOutcome_returns200WithVendorErrorJson() throws Exception {
        when(downstreamService.route(eq(ServiceType.A), any(RoutingRequest.class)))
            .thenReturn(new DownstreamResponse(RoutingResult.VENDOR_ERROR, Map.of("error", "downstream")));

        mockMvc.perform(post("/api/route/a")
                .contentType(MediaType.APPLICATION_JSON)
                .content(VALID_BODY))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.outcome").value("VENDOR_ERROR"));
    }

    @Test
    void routeA_circuitBreakerOpenOutcome_returns200WithCircuitBreakerOpenJson() throws Exception {
        when(downstreamService.route(eq(ServiceType.A), any(RoutingRequest.class)))
            .thenReturn(new DownstreamResponse(RoutingResult.CIRCUIT_BREAKER_OPEN, Map.of("error", "Circuit breaker open")));

        mockMvc.perform(post("/api/route/a")
                .contentType(MediaType.APPLICATION_JSON)
                .content(VALID_BODY))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.outcome").value("CIRCUIT_BREAKER_OPEN"));
    }

    @Test
    void routeA_bulkheadFullOutcome_returns200WithBulkheadFullJson() throws Exception {
        when(downstreamService.route(eq(ServiceType.A), any(RoutingRequest.class)))
            .thenReturn(new DownstreamResponse(RoutingResult.BULKHEAD_FULL, Map.of("error", "Queue overloaded")));

        mockMvc.perform(post("/api/route/a")
                .contentType(MediaType.APPLICATION_JSON)
                .content(VALID_BODY))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.outcome").value("BULKHEAD_FULL"));
    }

    @Test
    void routeA_invalidEnumValue_returns400() throws Exception {
        String badVendor = """
            {"vendor":"V3","payload":{},"headers":{}}
            """;

        mockMvc.perform(post("/api/route/a")
                .contentType(MediaType.APPLICATION_JSON)
                .content(badVendor))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.type").value("urn:adaptive-traffic-router:error:router_invalid_request"))
            .andExpect(jsonPath("$.title").value("Bad Request"))
            .andExpect(jsonPath("$.detail").value("Invalid request body"))
            .andExpect(jsonPath("$.errorCode").value("ROUTER_INVALID_REQUEST"))
            .andExpect(jsonPath("$.status").value(400));
    }

    @Test
    void routeA_malformedJson_returns400() throws Exception {
        mockMvc.perform(post("/api/route/a")
                .contentType(MediaType.APPLICATION_JSON)
                .content("not-json"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.type").value("urn:adaptive-traffic-router:error:router_invalid_request"))
            .andExpect(jsonPath("$.title").value("Bad Request"))
            .andExpect(jsonPath("$.detail").value("Invalid request body"))
            .andExpect(jsonPath("$.errorCode").value("ROUTER_INVALID_REQUEST"))
            .andExpect(jsonPath("$.status").value(400));
    }

    @Test
    void routeA_missingVendor_returns400ProblemDetail() throws Exception {
        String bodyMissingVendor = """
            {"payload":{"user":"u"},"headers":{}}
            """;

        mockMvc.perform(post("/api/route/a")
                .contentType(MediaType.APPLICATION_JSON)
                .content(bodyMissingVendor))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.type").value("urn:adaptive-traffic-router:error:router_validation_failed"))
            .andExpect(jsonPath("$.title").value("Bad Request"))
            .andExpect(jsonPath("$.detail").value("Request validation failed"))
            .andExpect(jsonPath("$.errorCode").value("ROUTER_VALIDATION_FAILED"))
            .andExpect(jsonPath("$.status").value(400));
    }

    @Test
    void routeA_nullPayload_returns400ProblemDetail() throws Exception {
        String bodyWithNullPayload = """
            {"vendor":"V1","payload":null,"headers":{}}
            """;

        mockMvc.perform(post("/api/route/a")
                .contentType(MediaType.APPLICATION_JSON)
                .content(bodyWithNullPayload))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.type").value("urn:adaptive-traffic-router:error:router_validation_failed"))
            .andExpect(jsonPath("$.title").value("Bad Request"))
            .andExpect(jsonPath("$.detail").value("Request validation failed"))
            .andExpect(jsonPath("$.errorCode").value("ROUTER_VALIDATION_FAILED"))
            .andExpect(jsonPath("$.status").value(400));
    }

    @Test
    void routeA_nullHeaders_returns400ProblemDetail() throws Exception {
        String bodyWithNullHeaders = """
            {"vendor":"V1","payload":{"user":"u"},"headers":null}
            """;

        mockMvc.perform(post("/api/route/a")
                .contentType(MediaType.APPLICATION_JSON)
                .content(bodyWithNullHeaders))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.type").value("urn:adaptive-traffic-router:error:router_validation_failed"))
            .andExpect(jsonPath("$.title").value("Bad Request"))
            .andExpect(jsonPath("$.detail").value("Request validation failed"))
            .andExpect(jsonPath("$.errorCode").value("ROUTER_VALIDATION_FAILED"))
            .andExpect(jsonPath("$.status").value(400));
    }

    @Test
    void routeA_emptyHeaders_areAllowed() throws Exception {
        String bodyWithEmptyHeaders = """
            {"vendor":"V1","payload":{"user":"u"},"headers":{}}
            """;

        when(downstreamService.route(eq(ServiceType.A), any(RoutingRequest.class)))
            .thenReturn(new DownstreamResponse(RoutingResult.OK, Map.of("message", "ok")));

        mockMvc.perform(post("/api/route/a")
                .contentType(MediaType.APPLICATION_JSON)
                .content(bodyWithEmptyHeaders))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.outcome").value("OK"));
    }

    @Test
    void routeA_unexpectedFailure_returns500ProblemDetailWithoutLeakingMessage() throws Exception {
        when(downstreamService.route(eq(ServiceType.A), any(RoutingRequest.class)))
            .thenThrow(new IllegalStateException("database password is broken"));

        mockMvc.perform(post("/api/route/a")
                .contentType(MediaType.APPLICATION_JSON)
                .content(VALID_BODY))
            .andExpect(status().isInternalServerError())
            .andExpect(jsonPath("$.type").value("urn:adaptive-traffic-router:error:router_internal_error"))
            .andExpect(jsonPath("$.title").value("Internal Server Error"))
            .andExpect(jsonPath("$.detail").value("Unexpected internal error"))
            .andExpect(jsonPath("$.errorCode").value("ROUTER_INTERNAL_ERROR"))
            .andExpect(jsonPath("$.status").value(500));

        Mockito.verify(downstreamService).route(eq(ServiceType.A), any(RoutingRequest.class));
    }

    @Test
    void routeA_recordsEndpointDurationTimer() throws Exception {
        var timer = meterRegistry.find(RouterController.METRIC_ENDPOINT_DURATION)
            .tag("endpoint", "A")
            .timer();
        long before = timer == null ? 0L : timer.count();

        when(downstreamService.route(eq(ServiceType.A), any(RoutingRequest.class)))
            .thenReturn(new DownstreamResponse(RoutingResult.OK, Map.of()));

        mockMvc.perform(post("/api/route/a")
                .contentType(MediaType.APPLICATION_JSON)
                .content(VALID_BODY))
            .andExpect(status().isOk());

        timer = meterRegistry.find(RouterController.METRIC_ENDPOINT_DURATION)
            .tag("endpoint", "A")
            .timer();
        assertThat(timer).isNotNull();
        assertThat(timer.count()).isEqualTo(before + 1);
    }
}
