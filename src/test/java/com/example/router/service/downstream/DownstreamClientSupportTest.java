package com.example.router.service.downstream;

import com.example.router.metrics.MetricTags;
import com.example.router.model.RoutingResult;
import com.example.router.model.ServiceType;
import com.example.router.model.VendorType;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import io.netty.channel.ConnectTimeoutException;
import io.github.resilience4j.bulkhead.BulkheadFullException;
import io.github.resilience4j.bulkhead.ThreadPoolBulkhead;
import io.github.resilience4j.bulkhead.ThreadPoolBulkheadConfig;
import io.github.resilience4j.bulkhead.ThreadPoolBulkheadRegistry;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.github.resilience4j.timelimiter.TimeLimiter;
import io.github.resilience4j.timelimiter.TimeLimiterConfig;
import io.github.resilience4j.timelimiter.TimeLimiterRegistry;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.netty.internal.shaded.reactor.pool.PoolAcquireTimeoutException;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;

import java.util.concurrent.Callable;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class DownstreamClientSupportTest {

    private WireMockServer wireMockServer;
    private SimpleMeterRegistry meterRegistry;
    private DownstreamMetricsRegistry metricsRegistry;
    private ScheduledExecutorService scheduler;

    @BeforeEach
    void setUp() {
        wireMockServer = new WireMockServer(WireMockConfiguration.options().dynamicPort());
        wireMockServer.start();

        meterRegistry = new SimpleMeterRegistry();
        metricsRegistry = new DownstreamMetricsRegistry(meterRegistry);
        metricsRegistry.init();
        scheduler = Executors.newScheduledThreadPool(2);
    }

    @AfterEach
    void tearDown() {
        if (wireMockServer != null) {
            wireMockServer.stop();
        }
        scheduler.shutdownNow();
    }

    private int wmPort() {
        return wireMockServer.port();
    }

    @Test
    void execute_bulkheadFull_returnsBulkheadFull() {
        ThreadPoolBulkhead bulkhead = mock(ThreadPoolBulkhead.class);
        BulkheadFullException bulkheadFull = mock(BulkheadFullException.class);
        when(bulkhead.submit(any(Callable.class))).thenThrow(bulkheadFull);

        ThreadPoolBulkheadRegistry bulkheadRegistry = mock(ThreadPoolBulkheadRegistry.class);
        when(bulkheadRegistry.bulkhead(VendorType.V1.resilienceKey())).thenReturn(bulkhead);

        CircuitBreaker circuitBreaker = CircuitBreaker.of(VendorType.V1.resilienceKey(), CircuitBreakerConfig.custom()
            .slidingWindowSize(10)
            .failureRateThreshold(50)
            .build());
        CircuitBreakerRegistry circuitBreakerRegistry = mock(CircuitBreakerRegistry.class);
        when(circuitBreakerRegistry.circuitBreaker(VendorType.V1.resilienceKey())).thenReturn(circuitBreaker);

        TimeLimiter timeLimiter = TimeLimiter.of(TimeLimiterConfig.custom()
            .timeoutDuration(Duration.ofSeconds(5))
            .build());
        TimeLimiterRegistry timeLimiterRegistry = mock(TimeLimiterRegistry.class);
        when(timeLimiterRegistry.timeLimiter(VendorType.V1.resilienceKey())).thenReturn(timeLimiter);

        WebClient webClient = WebClient.builder().baseUrl("http://localhost:" + wmPort()).build();
        var clientSupport = new TestDownstreamClientSupport(
            VendorType.V1, metricsRegistry, circuitBreakerRegistry, bulkheadRegistry,
            timeLimiterRegistry, scheduler, webClient);

        var response = clientSupport.executeForTest(ServiceType.A, Map.of("k", "v"));

        assertThat(response.getRoutingResult()).isEqualTo(RoutingResult.BULKHEAD_FULL);
        assertThat(response.getResponseBody()).containsEntry("error", "Queue overloaded");

        assertThat(circuitBreaker.getMetrics().getNumberOfFailedCalls()).isZero();

        Counter bulkheadCounter = meterRegistry.find(DownstreamMetricsRegistry.METRIC_BULKHEAD_REJECTED)
            .tag(MetricTags.VENDOR, VendorType.V1.name())
            .tag(MetricTags.GROUP, ServiceType.A.name())
            .counter();
        assertThat(bulkheadCounter).isNotNull();
        assertThat(bulkheadCounter.count()).isEqualTo(1.0);

        Timer latencyTimer = meterRegistry.find(DownstreamMetricsRegistry.METRIC_VENDOR_LATENCY)
            .tag(MetricTags.VENDOR, VendorType.V1.name())
            .timer();
        assertThat(latencyTimer).isNotNull();
        assertThat(latencyTimer.count()).isZero();
    }

    @Test
    void execute_bulkheadFull_doesNotRecordVendorError() {
        ThreadPoolBulkhead bulkhead = mock(ThreadPoolBulkhead.class);
        BulkheadFullException bulkheadFull = mock(BulkheadFullException.class);
        when(bulkhead.submit(any(Callable.class))).thenThrow(bulkheadFull);

        ThreadPoolBulkheadRegistry bulkheadRegistry = mock(ThreadPoolBulkheadRegistry.class);
        when(bulkheadRegistry.bulkhead(VendorType.V1.resilienceKey())).thenReturn(bulkhead);

        CircuitBreaker circuitBreaker = CircuitBreaker.of(VendorType.V1.resilienceKey(), CircuitBreakerConfig.custom()
            .slidingWindowSize(10)
            .failureRateThreshold(50)
            .build());
        CircuitBreakerRegistry circuitBreakerRegistry = mock(CircuitBreakerRegistry.class);
        when(circuitBreakerRegistry.circuitBreaker(VendorType.V1.resilienceKey())).thenReturn(circuitBreaker);

        TimeLimiter timeLimiter = TimeLimiter.of(TimeLimiterConfig.custom()
            .timeoutDuration(Duration.ofSeconds(5))
            .build());
        TimeLimiterRegistry timeLimiterRegistry = mock(TimeLimiterRegistry.class);
        when(timeLimiterRegistry.timeLimiter(VendorType.V1.resilienceKey())).thenReturn(timeLimiter);

        WebClient webClient = WebClient.builder().baseUrl("http://localhost:" + wmPort()).build();
        var clientSupport = new TestDownstreamClientSupport(
            VendorType.V1, metricsRegistry, circuitBreakerRegistry, bulkheadRegistry,
            timeLimiterRegistry, scheduler, webClient);

        clientSupport.executeForTest(ServiceType.A, Map.of("k", "v"));

        Counter errorCounter = meterRegistry.find(DownstreamMetricsRegistry.METRIC_VENDOR_ERROR)
            .tag(MetricTags.VENDOR, VendorType.V1.name())
            .counter();
        assertThat(errorCounter).isNotNull();
        assertThat(errorCounter.count()).isZero();

        Timer latencyTimer = meterRegistry.find(DownstreamMetricsRegistry.METRIC_VENDOR_LATENCY)
            .tag(MetricTags.VENDOR, VendorType.V1.name())
            .timer();
        assertThat(latencyTimer).isNotNull();
        assertThat(latencyTimer.count()).isZero();
    }

    @Test
    void execute_circuitBreakerOpen_returnsCircuitBreakerOpen() {
        CircuitBreaker circuitBreaker = CircuitBreaker.of(VendorType.V1.resilienceKey(), CircuitBreakerConfig.custom()
            .slidingWindowSize(10)
            .failureRateThreshold(50)
            .build());
        circuitBreaker.transitionToOpenState();
        assertThat(circuitBreaker.getState()).isEqualTo(io.github.resilience4j.circuitbreaker.CircuitBreaker.State.OPEN);

        ThreadPoolBulkhead bulkhead = ThreadPoolBulkhead.of(VendorType.V1.resilienceKey(), ThreadPoolBulkheadConfig.custom()
            .coreThreadPoolSize(4)
            .maxThreadPoolSize(4)
            .queueCapacity(10)
            .build());
        ThreadPoolBulkheadRegistry bulkheadRegistry = mock(ThreadPoolBulkheadRegistry.class);
        when(bulkheadRegistry.bulkhead(VendorType.V1.resilienceKey())).thenReturn(bulkhead);

        CircuitBreakerRegistry circuitBreakerRegistry = mock(CircuitBreakerRegistry.class);
        when(circuitBreakerRegistry.circuitBreaker(VendorType.V1.resilienceKey())).thenReturn(circuitBreaker);

        TimeLimiter timeLimiter = TimeLimiter.of(TimeLimiterConfig.custom()
            .timeoutDuration(Duration.ofSeconds(5))
            .build());
        TimeLimiterRegistry timeLimiterRegistry = mock(TimeLimiterRegistry.class);
        when(timeLimiterRegistry.timeLimiter(VendorType.V1.resilienceKey())).thenReturn(timeLimiter);

        WebClient webClient = WebClient.builder().baseUrl("http://localhost:" + wmPort()).build();
        var clientSupport = new TestDownstreamClientSupport(
            VendorType.V1, metricsRegistry, circuitBreakerRegistry, bulkheadRegistry,
            timeLimiterRegistry, scheduler, webClient);

        wireMockServer.stubFor(post(urlEqualTo("/"))
            .willReturn(aResponse()
                .withStatus(200)
                .withHeader("Content-Type", "application/json")
                .withBody("{\"ok\":true}")));

        var response = clientSupport.executeForTest(ServiceType.A, Map.of("k", "v"));

        assertThat(response.getRoutingResult()).isEqualTo(RoutingResult.CIRCUIT_BREAKER_OPEN);
        assertThat(response.getResponseBody()).containsEntry("error", "Circuit breaker open");
    }

    @Test
    void execute_timeout_returnsVendorTimeout() {
        wireMockServer.stubFor(post(urlEqualTo("/"))
            .willReturn(aResponse()
                .withStatus(200)
                .withHeader("Content-Type", "application/json")
                .withBody("{\"ok\":true}")
                .withFixedDelay(1000)));

        CircuitBreaker circuitBreaker = CircuitBreaker.of(VendorType.V1.resilienceKey(), CircuitBreakerConfig.custom()
            .slidingWindowSize(10)
            .failureRateThreshold(50)
            .build());
        CircuitBreakerRegistry circuitBreakerRegistry = mock(CircuitBreakerRegistry.class);
        when(circuitBreakerRegistry.circuitBreaker(VendorType.V1.resilienceKey())).thenReturn(circuitBreaker);

        ThreadPoolBulkhead bulkhead = ThreadPoolBulkhead.of(VendorType.V1.resilienceKey(), ThreadPoolBulkheadConfig.custom()
            .coreThreadPoolSize(4)
            .maxThreadPoolSize(4)
            .queueCapacity(10)
            .build());
        ThreadPoolBulkheadRegistry bulkheadRegistry = mock(ThreadPoolBulkheadRegistry.class);
        when(bulkheadRegistry.bulkhead(VendorType.V1.resilienceKey())).thenReturn(bulkhead);

        TimeLimiter timeLimiter = TimeLimiter.of(TimeLimiterConfig.custom()
            .timeoutDuration(Duration.ofMillis(50))
            .build());
        TimeLimiterRegistry timeLimiterRegistry = mock(TimeLimiterRegistry.class);
        when(timeLimiterRegistry.timeLimiter(VendorType.V1.resilienceKey())).thenReturn(timeLimiter);

        WebClient webClient = WebClient.builder()
            .baseUrl("http://localhost:" + wmPort())
            .build();
        var clientSupport = new TestDownstreamClientSupport(
            VendorType.V1, metricsRegistry, circuitBreakerRegistry, bulkheadRegistry,
            timeLimiterRegistry, scheduler, webClient);

        var response = clientSupport.executeForTest(ServiceType.A, Map.of("k", "v"));

        assertThat(response.getRoutingResult()).isEqualTo(RoutingResult.VENDOR_TIMEOUT);
        assertThat(response.getResponseBody()).containsEntry("error", "Vendor timeout");
    }

    @Test
    void isTimeoutCause_recognizesConnectTimeout() {
        assertThat(DownstreamClientSupport.isTimeoutCause(new ConnectTimeoutException("connect timed out"))).isTrue();
        assertThat(DownstreamClientSupport.isTimeoutCause(
                new ExecutionException(new ConnectTimeoutException("connect timed out")))).isTrue();
    }

    @Test
    void isTimeoutCause_recognizesPoolAcquireTimeout() {
        assertThat(DownstreamClientSupport.isTimeoutCause(
                new PoolAcquireTimeoutException(Duration.ofMillis(50)))).isTrue();
    }

    @Test
    void execute_http500_recordsCircuitBreakerFailureAndReturnsVendorError() {
        wireMockServer.stubFor(post(urlEqualTo("/"))
            .willReturn(aResponse()
                .withStatus(500)
                .withHeader("Content-Type", "application/json")
                .withBody("{\"error\":\"internal\"}")));

        CircuitBreaker circuitBreaker = CircuitBreaker.of(VendorType.V1.resilienceKey(), CircuitBreakerConfig.custom()
            .slidingWindowSize(10)
            .failureRateThreshold(50)
            .build());
        long failedBefore = circuitBreaker.getMetrics().getNumberOfFailedCalls();

        CircuitBreakerRegistry circuitBreakerRegistry = mock(CircuitBreakerRegistry.class);
        when(circuitBreakerRegistry.circuitBreaker(VendorType.V1.resilienceKey())).thenReturn(circuitBreaker);

        ThreadPoolBulkhead bulkhead = ThreadPoolBulkhead.of(VendorType.V1.resilienceKey(), ThreadPoolBulkheadConfig.custom()
            .coreThreadPoolSize(4)
            .maxThreadPoolSize(4)
            .queueCapacity(10)
            .build());
        ThreadPoolBulkheadRegistry bulkheadRegistry = mock(ThreadPoolBulkheadRegistry.class);
        when(bulkheadRegistry.bulkhead(VendorType.V1.resilienceKey())).thenReturn(bulkhead);

        TimeLimiter timeLimiter = TimeLimiter.of(TimeLimiterConfig.custom()
            .timeoutDuration(Duration.ofSeconds(5))
            .build());
        TimeLimiterRegistry timeLimiterRegistry = mock(TimeLimiterRegistry.class);
        when(timeLimiterRegistry.timeLimiter(VendorType.V1.resilienceKey())).thenReturn(timeLimiter);

        WebClient webClient = WebClient.builder()
            .baseUrl("http://localhost:" + wmPort())
            .build();
        var clientSupport = new TestDownstreamClientSupport(
            VendorType.V1, metricsRegistry, circuitBreakerRegistry, bulkheadRegistry,
            timeLimiterRegistry, scheduler, webClient);

        var response = clientSupport.executeForTest(ServiceType.A, Map.of("k", "v"));

        assertThat(response.getRoutingResult()).isEqualTo(RoutingResult.VENDOR_ERROR);
        assertThat(response.getResponseBody()).containsKey("error");
        assertThat(circuitBreaker.getMetrics().getNumberOfFailedCalls()).isEqualTo(failedBefore + 1);
    }

    @Test
    void execute_http404_returnsVendorError() {
        wireMockServer.stubFor(post(urlEqualTo("/"))
            .willReturn(aResponse()
                .withStatus(404)
                .withHeader("Content-Type", "application/json")
                .withBody("{\"detail\":\"missing\"}")));

        CircuitBreaker circuitBreaker = CircuitBreaker.of(VendorType.V1.resilienceKey(), CircuitBreakerConfig.custom()
            .slidingWindowSize(10)
            .failureRateThreshold(50)
            .build());
        CircuitBreakerRegistry circuitBreakerRegistry = mock(CircuitBreakerRegistry.class);
        when(circuitBreakerRegistry.circuitBreaker(VendorType.V1.resilienceKey())).thenReturn(circuitBreaker);

        ThreadPoolBulkhead bulkhead = ThreadPoolBulkhead.of(VendorType.V1.resilienceKey(), ThreadPoolBulkheadConfig.custom()
            .coreThreadPoolSize(4)
            .maxThreadPoolSize(4)
            .queueCapacity(10)
            .build());
        ThreadPoolBulkheadRegistry bulkheadRegistry = mock(ThreadPoolBulkheadRegistry.class);
        when(bulkheadRegistry.bulkhead(VendorType.V1.resilienceKey())).thenReturn(bulkhead);

        TimeLimiter timeLimiter = TimeLimiter.of(TimeLimiterConfig.custom()
            .timeoutDuration(Duration.ofSeconds(5))
            .build());
        TimeLimiterRegistry timeLimiterRegistry = mock(TimeLimiterRegistry.class);
        when(timeLimiterRegistry.timeLimiter(VendorType.V1.resilienceKey())).thenReturn(timeLimiter);

        WebClient webClient = WebClient.builder()
            .baseUrl("http://localhost:" + wmPort())
            .build();
        var clientSupport = new TestDownstreamClientSupport(
            VendorType.V1, metricsRegistry, circuitBreakerRegistry, bulkheadRegistry,
            timeLimiterRegistry, scheduler, webClient);

        var response = clientSupport.executeForTest(ServiceType.A, Map.of("k", "v"));

        assertThat(response.getRoutingResult()).isEqualTo(RoutingResult.VENDOR_ERROR);
        assertThat(response.getResponseBody()).containsEntry("detail", "missing");
    }

    @Test
    void execute_http429_returnsVendorError() {
        wireMockServer.stubFor(post(urlEqualTo("/"))
            .willReturn(aResponse()
                .withStatus(429)
                .withHeader("Content-Type", "application/json")
                .withBody("{\"retryAfter\":30}")));

        CircuitBreaker circuitBreaker = CircuitBreaker.of(VendorType.V1.resilienceKey(), CircuitBreakerConfig.custom()
            .slidingWindowSize(10)
            .failureRateThreshold(50)
            .build());
        CircuitBreakerRegistry circuitBreakerRegistry = mock(CircuitBreakerRegistry.class);
        when(circuitBreakerRegistry.circuitBreaker(VendorType.V1.resilienceKey())).thenReturn(circuitBreaker);

        ThreadPoolBulkhead bulkhead = ThreadPoolBulkhead.of(VendorType.V1.resilienceKey(), ThreadPoolBulkheadConfig.custom()
            .coreThreadPoolSize(4)
            .maxThreadPoolSize(4)
            .queueCapacity(10)
            .build());
        ThreadPoolBulkheadRegistry bulkheadRegistry = mock(ThreadPoolBulkheadRegistry.class);
        when(bulkheadRegistry.bulkhead(VendorType.V1.resilienceKey())).thenReturn(bulkhead);

        TimeLimiter timeLimiter = TimeLimiter.of(TimeLimiterConfig.custom()
            .timeoutDuration(Duration.ofSeconds(5))
            .build());
        TimeLimiterRegistry timeLimiterRegistry = mock(TimeLimiterRegistry.class);
        when(timeLimiterRegistry.timeLimiter(VendorType.V1.resilienceKey())).thenReturn(timeLimiter);

        WebClient webClient = WebClient.builder()
            .baseUrl("http://localhost:" + wmPort())
            .build();
        var clientSupport = new TestDownstreamClientSupport(
            VendorType.V1, metricsRegistry, circuitBreakerRegistry, bulkheadRegistry,
            timeLimiterRegistry, scheduler, webClient);

        var response = clientSupport.executeForTest(ServiceType.A, Map.of("k", "v"));

        assertThat(response.getRoutingResult()).isEqualTo(RoutingResult.VENDOR_ERROR);
        assertThat(response.getResponseBody()).containsEntry("retryAfter", 30);
    }

    @Test
    void execute_vendor4xx5xx_returnsVendorError() {
        wireMockServer.stubFor(post(urlEqualTo("/"))
            .willReturn(aResponse()
                .withStatus(500)
                .withHeader("Content-Type", "application/json")
                .withBody("{\"error\":\"internal\"}")));

        CircuitBreaker circuitBreaker = CircuitBreaker.of(VendorType.V1.resilienceKey(), CircuitBreakerConfig.custom()
            .slidingWindowSize(10)
            .failureRateThreshold(50)
            .build());
        CircuitBreakerRegistry circuitBreakerRegistry = mock(CircuitBreakerRegistry.class);
        when(circuitBreakerRegistry.circuitBreaker(VendorType.V1.resilienceKey())).thenReturn(circuitBreaker);

        ThreadPoolBulkhead bulkhead = ThreadPoolBulkhead.of(VendorType.V1.resilienceKey(), ThreadPoolBulkheadConfig.custom()
            .coreThreadPoolSize(4)
            .maxThreadPoolSize(4)
            .queueCapacity(10)
            .build());
        ThreadPoolBulkheadRegistry bulkheadRegistry = mock(ThreadPoolBulkheadRegistry.class);
        when(bulkheadRegistry.bulkhead(VendorType.V1.resilienceKey())).thenReturn(bulkhead);

        TimeLimiter timeLimiter = TimeLimiter.of(TimeLimiterConfig.custom()
            .timeoutDuration(Duration.ofSeconds(5))
            .build());
        TimeLimiterRegistry timeLimiterRegistry = mock(TimeLimiterRegistry.class);
        when(timeLimiterRegistry.timeLimiter(VendorType.V1.resilienceKey())).thenReturn(timeLimiter);

        WebClient webClient = WebClient.builder()
            .baseUrl("http://localhost:" + wmPort())
            .build();
        var clientSupport = new TestDownstreamClientSupport(
            VendorType.V1, metricsRegistry, circuitBreakerRegistry, bulkheadRegistry,
            timeLimiterRegistry, scheduler, webClient);

        var response = clientSupport.executeForTest(ServiceType.A, Map.of("k", "v"));

        assertThat(response.getRoutingResult()).isEqualTo(RoutingResult.VENDOR_ERROR);
        assertThat(response.getResponseBody()).containsKey("error");
    }

    @Test
    void execute_success_returnsOk() {
        wireMockServer.stubFor(post(urlEqualTo("/"))
            .willReturn(aResponse()
                .withStatus(200)
                .withHeader("Content-Type", "application/json")
                .withBody("{\"message\":\"vendor-v1\",\"valid\":true}")));

        CircuitBreaker circuitBreaker = CircuitBreaker.of(VendorType.V1.resilienceKey(), CircuitBreakerConfig.custom()
            .slidingWindowSize(10)
            .failureRateThreshold(50)
            .build());
        CircuitBreakerRegistry circuitBreakerRegistry = mock(CircuitBreakerRegistry.class);
        when(circuitBreakerRegistry.circuitBreaker(VendorType.V1.resilienceKey())).thenReturn(circuitBreaker);

        ThreadPoolBulkhead bulkhead = ThreadPoolBulkhead.of(VendorType.V1.resilienceKey(), ThreadPoolBulkheadConfig.custom()
            .coreThreadPoolSize(4)
            .maxThreadPoolSize(4)
            .queueCapacity(10)
            .build());
        ThreadPoolBulkheadRegistry bulkheadRegistry = mock(ThreadPoolBulkheadRegistry.class);
        when(bulkheadRegistry.bulkhead(VendorType.V1.resilienceKey())).thenReturn(bulkhead);

        TimeLimiter timeLimiter = TimeLimiter.of(TimeLimiterConfig.custom()
            .timeoutDuration(Duration.ofSeconds(5))
            .build());
        TimeLimiterRegistry timeLimiterRegistry = mock(TimeLimiterRegistry.class);
        when(timeLimiterRegistry.timeLimiter(VendorType.V1.resilienceKey())).thenReturn(timeLimiter);

        WebClient webClient = WebClient.builder()
            .baseUrl("http://localhost:" + wmPort())
            .build();
        var clientSupport = new TestDownstreamClientSupport(
            VendorType.V1, metricsRegistry, circuitBreakerRegistry, bulkheadRegistry,
            timeLimiterRegistry, scheduler, webClient);

        var response = clientSupport.executeForTest(ServiceType.A, Map.of("k", "v"));

        assertThat(response.getRoutingResult()).isEqualTo(RoutingResult.OK);
        assertThat(response.getResponseBody()).containsEntry("message", "vendor-v1");
        assertThat(response.getResponseBody()).containsEntry("valid", true);
    }

    private static class TestDownstreamClientSupport extends DownstreamClientSupport {
        private final WebClient webClient;

        TestDownstreamClientSupport(
            VendorType vendorType,
            DownstreamMetricsRegistry metricsRegistry,
            CircuitBreakerRegistry circuitBreakerRegistry,
            ThreadPoolBulkheadRegistry bulkheadRegistry,
            TimeLimiterRegistry timeLimiterRegistry,
            ScheduledExecutorService scheduler,
            WebClient webClient) {
            super(vendorType, metricsRegistry, circuitBreakerRegistry, bulkheadRegistry, timeLimiterRegistry, scheduler);
            this.webClient = webClient;
        }

        DownstreamResponse executeForTest(ServiceType trafficClass, Object payload) {
            return execute(trafficClass, webClient, payload);
        }
    }
}
