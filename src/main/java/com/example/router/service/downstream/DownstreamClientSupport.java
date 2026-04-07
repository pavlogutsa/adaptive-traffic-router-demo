package com.example.router.service.downstream;

import com.example.router.model.ServiceType;
import com.example.router.model.VendorType;
import com.example.router.model.RoutingResult;
import io.netty.channel.ConnectTimeoutException;
import io.github.resilience4j.bulkhead.BulkheadFullException;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeoutException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import io.github.resilience4j.bulkhead.ThreadPoolBulkhead;
import io.github.resilience4j.bulkhead.ThreadPoolBulkheadRegistry;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.github.resilience4j.timelimiter.TimeLimiter;
import io.github.resilience4j.timelimiter.TimeLimiterRegistry;
import java.time.Duration;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ScheduledExecutorService;
import java.util.function.Supplier;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpStatusCode;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;
import reactor.netty.http.client.PrematureCloseException;
import reactor.netty.http.client.HttpClientRequest;
import io.netty.handler.timeout.ReadTimeoutException;

@Slf4j
@RequiredArgsConstructor
public class DownstreamClientSupport {
    private final VendorType vendorType;
    private final DownstreamMetricsRegistry metricsRegistry;
    private final CircuitBreakerRegistry circuitBreakerRegistry;
    private final ThreadPoolBulkheadRegistry bulkheadRegistry;
    private final TimeLimiterRegistry timeLimiterRegistry;
    private final ScheduledExecutorService timeLimiterScheduler;

    protected DownstreamResponse execute(
        ServiceType trafficClass,
        WebClient webClient,
        Object payload
    ) {
        // Resilience instances are keyed by vendor only — both traffic classes
        // share the same CB, bulkhead, and TimeLimiter per vendor.
        String resilienceInstance = vendorType.resilienceKey();
        CircuitBreaker circuitBreaker = circuitBreakerRegistry.circuitBreaker(resilienceInstance);
        ThreadPoolBulkhead bulkhead = bulkheadRegistry.bulkhead(resilienceInstance);
        TimeLimiter timeLimiter = timeLimiterRegistry.timeLimiter(resilienceInstance);

        // The TimeLimiter is the public semantic timeout boundary. Configure Netty slightly
        // shorter only as a cleanup/backstop timeout so the HTTP client can cancel and release
        // resources before the outer TimeLimiter completes exceptionally.
        Duration timeLimiterTimeout = timeLimiter.getTimeLimiterConfig().getTimeoutDuration();
        Duration candidateNettyTimeout = timeLimiterTimeout.minusMillis(20);
        final Duration nettyTimeout = (!candidateNettyTimeout.isPositive() || candidateNettyTimeout.isZero())
                ? timeLimiterTimeout
                : candidateNettyTimeout;

        Supplier<CompletionStage<DownstreamRawResponse>> supplier = () ->
            webClient.post()
                .uri("/")
                .bodyValue(payload)
                .httpRequest(req -> {
                    // Spring Framework 6.1 does not expose responseTimeout on RequestHeadersSpec;
                    // reach through to the Reactor Netty layer instead.
                    if (req.getNativeRequest() instanceof HttpClientRequest nettyReq) {
                        nettyReq.responseTimeout(nettyTimeout);
                    }
                })
                .exchangeToMono(response -> toRawResponse(response.statusCode(), response.bodyToMono(new ParameterizedTypeReference<>() {})))
                .toFuture();

        Supplier<CompletionStage<DownstreamRawResponse>> decorated = CircuitBreaker
            .decorateCompletionStage(circuitBreaker, supplier);
        Supplier<CompletionStage<DownstreamRawResponse>> timeLimited =
            TimeLimiter.decorateCompletionStage(timeLimiter, timeLimiterScheduler, decorated);

        long start = System.nanoTime();
        try {
            CompletionStage<DownstreamRawResponse> stage = bulkhead.submit(
                () -> timeLimited.get().toCompletableFuture().get()
            );
            DownstreamRawResponse raw = stage.toCompletableFuture().get();
            long latencyMs = Duration.ofNanos(System.nanoTime() - start).toMillis();
            metricsRegistry.recordSuccess(vendorType, latencyMs);
            return new DownstreamResponse(RoutingResult.OK, raw.body());
        } catch (CallNotPermittedException ex) {
            long latencyMs = Duration.ofNanos(System.nanoTime() - start).toMillis();
            metricsRegistry.recordError(vendorType, latencyMs);
            return new DownstreamResponse(RoutingResult.CIRCUIT_BREAKER_OPEN, Map.<String, Object>of("error", "Circuit breaker open"));
        } catch (BulkheadFullException ex) {
            metricsRegistry.recordBulkheadRejected(vendorType, trafficClass);
            log.warn("Bulkhead rejected: failure_type=BULKHEAD_FULL vendor={} bulkhead={}",
                vendorType, resilienceInstance);
            return new DownstreamResponse(RoutingResult.BULKHEAD_FULL, Map.<String, Object>of("error", "Queue overloaded"));
        } catch (Exception ex) {
            long latencyMs = Duration.ofNanos(System.nanoTime() - start).toMillis();
            metricsRegistry.recordError(vendorType, latencyMs);
            // Single cause-chain walk: classify as circuit-breaker rejection, vendor HTTP error,
            // bounded timeout, or generic error. Lower-level timeout source differences are an
            // internal detail; the public routing result stays VENDOR_TIMEOUT.
            Throwable cause = ex;
            while (cause != null) {
                if (cause instanceof CallNotPermittedException) {
                    return new DownstreamResponse(RoutingResult.CIRCUIT_BREAKER_OPEN, Map.<String, Object>of("error", "Circuit breaker open"));
                }
                if (cause instanceof VendorHttpException vendorEx) {
                    return new DownstreamResponse(RoutingResult.VENDOR_ERROR, vendorEx.getBody());
                }
                if (isTimeoutCause(cause)) {
                    return new DownstreamResponse(RoutingResult.VENDOR_TIMEOUT, Map.<String, Object>of("error", "Vendor timeout"));
                }
                cause = cause.getCause();
            }
            return new DownstreamResponse(RoutingResult.VENDOR_ERROR, Map.<String, Object>of("error", ex.getMessage()));
        }
    }

    private Mono<DownstreamRawResponse> toRawResponse(HttpStatusCode status, Mono<Map<String, Object>> bodyMono) {
        return bodyMono.defaultIfEmpty(Map.of())
            .map(body -> {
                if (status.isError()) {
                    // Throw inside the supplier so the circuit breaker decorator records this
                    // as a failure rather than a successful call that returned an error value.
                    throw new VendorHttpException(status.value(), body);
                }
                return new DownstreamRawResponse(status.value(), body);
            });
    }

    private record DownstreamRawResponse(int status, Map<String, Object> body) {
    }

    static boolean isTimeoutCause(Throwable cause) {
        return cause instanceof TimeoutException
                || cause instanceof ConnectTimeoutException
                || cause instanceof ReadTimeoutException
                // Treat premature close as a bounded transport timeout-style failure for the
                // public routing contract rather than surfacing lower-level transport detail.
                || cause instanceof PrematureCloseException
                || cause instanceof ExecutionException && cause.getCause() != null && isTimeoutCause(cause.getCause());
    }
}
