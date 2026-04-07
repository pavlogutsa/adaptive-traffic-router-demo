package com.example.router.service.downstream;

import com.example.router.model.RoutingRequest;
import com.example.router.model.RoutingResult;
import com.example.router.model.ServiceType;
import com.example.router.model.VendorType;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import io.github.resilience4j.bulkhead.ThreadPoolBulkheadConfig;
import io.github.resilience4j.bulkhead.ThreadPoolBulkheadRegistry;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.github.resilience4j.timelimiter.TimeLimiterConfig;
import io.github.resilience4j.timelimiter.TimeLimiterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.reactive.function.client.WebClient;

import java.time.Duration;
import java.util.EnumMap;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.equalToJson;
import static com.github.tomakehurst.wiremock.client.WireMock.matchingJsonPath;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Wiring tests for {@link Vendor1Client} / {@link Vendor2Client}: resilience keys, base URL, and shared request JSON shape.
 */
class VendorClientsWireMockTest {

    private WireMockServer wireMockServer;
    private ScheduledExecutorService scheduler;

    @BeforeEach
    void startWireMock() {
        wireMockServer = new WireMockServer(WireMockConfiguration.options().dynamicPort());
        wireMockServer.start();
        scheduler = Executors.newScheduledThreadPool(4);
    }

    @AfterEach
    void stopWireMock() {
        if (wireMockServer != null) {
            wireMockServer.stop();
        }
        scheduler.shutdownNow();
    }

    @Test
    void vendor1Client_postsSharedRequestJsonAndUsesResilienceKeyPrefix() throws Exception {
        wireMockServer.stubFor(post(urlEqualTo("/"))
            .willReturn(aResponse()
                .withStatus(200)
                .withHeader("Content-Type", "application/json")
                .withBody("{\"ok\":true}")));

        DownstreamProperties props = vendorProps("http://localhost:" + wireMockServer.port());
        var deps = resilienceStack();

        var client = new Vendor1Client(
            WebClient.builder(),
            props,
            deps.metrics(),
            deps.circuitBreakers(),
            deps.bulkheads(),
            deps.timeLimiters(),
            scheduler
        );

        assertThat(client.vendorType()).isEqualTo(VendorType.V1);

        var request = new RoutingRequest(
            VendorType.V1,
            Map.of("user", "u1", "amount", 5),
            Map.of("x-trace", "abc"));
        var response = client.call(request, ServiceType.A);

        assertThat(response.getRoutingResult()).isEqualTo(RoutingResult.OK);
        assertThat(response.getResponseBody()).containsEntry("ok", true);

        wireMockServer.verify(1, postRequestedFor(urlEqualTo("/"))
            .withRequestBody(equalToJson("""
                {
                  "payload": {
                    "user": "u1",
                    "amount": 5
                  },
                  "headers": {
                    "x-trace": "abc"
                  }
                }
                """))
            .withRequestBody(matchingJsonPath("$.payload.user", equalTo("u1")))
            .withRequestBody(matchingJsonPath("$.payload.amount", equalTo("5")))
            .withRequestBody(matchingJsonPath("$.headers['x-trace']", equalTo("abc"))));
    }

    @Test
    void vendor2Client_postsSharedRequestJson() throws Exception {
        wireMockServer.stubFor(post(urlEqualTo("/"))
            .willReturn(aResponse()
                .withStatus(200)
                .withHeader("Content-Type", "application/json")
                .withBody("{\"ok\":true}")));

        DownstreamProperties props = vendorProps("http://localhost:" + wireMockServer.port());
        var deps = resilienceStack();

        var client = new Vendor2Client(
            WebClient.builder(),
            props,
            deps.metrics(),
            deps.circuitBreakers(),
            deps.bulkheads(),
            deps.timeLimiters(),
            scheduler
        );

        assertThat(client.vendorType()).isEqualTo(VendorType.V2);

        var request = new RoutingRequest(
            VendorType.V2,
            Map.of("ref", "r9"),
            Map.of("source", "test"));
        var response = client.call(request, ServiceType.B);

        assertThat(response.getRoutingResult()).isEqualTo(RoutingResult.OK);

        wireMockServer.verify(1, postRequestedFor(urlEqualTo("/"))
            .withRequestBody(matchingJsonPath("$.payload.ref", equalTo("r9")))
            .withRequestBody(matchingJsonPath("$.headers.source", equalTo("test"))));

        assertThat(VendorType.V2.resilienceKey()).isEqualTo("v2");
    }

    private static DownstreamProperties vendorProps(String baseUrlForBoth) {
        Map<VendorType, DownstreamProperties.VendorConfig> vendors = new EnumMap<>(VendorType.class);
        for (VendorType v : VendorType.values()) {
            vendors.put(v, new DownstreamProperties.VendorConfig(baseUrlForBoth));
        }
        return new DownstreamProperties(200, 200, vendors);
    }

    private ResilienceStack resilienceStack() {
        SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry();
        DownstreamMetricsRegistry metrics = new DownstreamMetricsRegistry(meterRegistry);
        metrics.init();

        CircuitBreakerRegistry cbReg = CircuitBreakerRegistry.ofDefaults();
        ThreadPoolBulkheadRegistry bhReg = ThreadPoolBulkheadRegistry.ofDefaults();
        TimeLimiterRegistry tlReg = TimeLimiterRegistry.ofDefaults();

        CircuitBreakerConfig cbConfig = CircuitBreakerConfig.custom()
            .slidingWindowSize(20)
            .failureRateThreshold(50)
            .recordExceptions(VendorHttpException.class)
            .build();

        for (VendorType v : VendorType.values()) {
            String key = v.resilienceKey();
            cbReg.circuitBreaker(key, cbConfig);
            bhReg.bulkhead(key, ThreadPoolBulkheadConfig.custom()
                .coreThreadPoolSize(8)
                .maxThreadPoolSize(8)
                .queueCapacity(50)
                .build());
            tlReg.timeLimiter(key, TimeLimiterConfig.custom()
                .timeoutDuration(Duration.ofSeconds(5))
                .build());
        }
        return new ResilienceStack(metrics, cbReg, bhReg, tlReg);
    }

    private record ResilienceStack(
        DownstreamMetricsRegistry metrics,
        CircuitBreakerRegistry circuitBreakers,
        ThreadPoolBulkheadRegistry bulkheads,
        TimeLimiterRegistry timeLimiters
    ) {
    }
}
