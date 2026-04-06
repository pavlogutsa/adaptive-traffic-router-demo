package com.example.router.ratelimit;

import com.example.router.metrics.MetricTags;
import com.example.router.model.ServiceType;
import com.example.router.model.VendorType;
import io.github.bucket4j.Bandwidth;
import io.github.bucket4j.Bucket;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.PostConstruct;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * Fixed in-memory rate limiter per (VendorType, ServiceType).
 * RPS limits are configured via router.rate-limiter.rps in application.yml.
 */
@Component
@RequiredArgsConstructor
public class FixedRateLimiterService {
    private final MeterRegistry meterRegistry;
    private final RateLimiterProperties rateLimiterProperties;
    private final Map<String, Bucket> buckets = new HashMap<>();
    private final Map<String, Counter> allowedCounters = new HashMap<>();
    private final Map<String, Counter> deniedCounters = new HashMap<>();

    public static final String METRIC_TOKEN_ALLOWED = "token_allowed_total";
    public static final String METRIC_TOKEN_DENIED  = "token_denied_total";

    @PostConstruct
    void init() {
        for (VendorType vendor : VendorType.values()) {
            for (ServiceType trafficClass : ServiceType.values()) {
                String key = key(vendor, trafficClass);
                int rps = rpsFor(vendor, trafficClass);
                buckets.put(key, buildBucket(rps, trafficClass));
                allowedCounters.put(key, Counter.builder(METRIC_TOKEN_ALLOWED)
                    .tag(MetricTags.VENDOR, vendor.name())
                    .tag(MetricTags.TRAFFIC_CLASS, trafficClass.name())
                    .register(meterRegistry));
                deniedCounters.put(key, Counter.builder(METRIC_TOKEN_DENIED)
                    .tag(MetricTags.VENDOR, vendor.name())
                    .tag(MetricTags.TRAFFIC_CLASS, trafficClass.name())
                    .register(meterRegistry));
            }
        }
    }

    public boolean tryConsume(VendorType vendor, ServiceType trafficClass) {
        String key = key(vendor, trafficClass);
        boolean allowed = buckets.get(key).tryConsume(1);
        if (allowed) {
            allowedCounters.get(key).increment();
        } else {
            deniedCounters.get(key).increment();
        }
        return allowed;
    }

    private static String key(VendorType vendor, ServiceType trafficClass) {
        return vendor.resilienceKey(trafficClass);
    }

    private int rpsFor(VendorType vendor, ServiceType trafficClass) {
        return rateLimiterProperties.getRps().get(vendor).get(trafficClass);
    }

    /** Package-private for tests that validate A vs B refill semantics. */
    static Bucket buildBucket(int tokensPerSecond, ServiceType trafficClass) {
        // A-class: greedy refill drips tokens continuously (tokensPerSecond / 1s), so the bucket
        // never hits zero mid-second. This prevents the sawtooth gap where requests arriving at
        // the bottom of an intervally refill cycle get spuriously denied even when the sustained
        // rate is well under the limit. A has a zero-queue bulkhead — transient denials from a
        // refill gap would incorrectly appear as rate-limit events.
        //
        // B-class: intervally refill adds all tokens at once each second, making the full burst
        // budget available immediately at refill. This suits B's bounded-queue design: a burst of
        // B requests can consume the whole second's allocation instantly and then queue while
        // waiting for the next refill, rather than being denied for arriving before a drip arrives.
        Bandwidth bandwidth = trafficClass == ServiceType.A
            ? Bandwidth.builder()
                .capacity(tokensPerSecond)
                .refillGreedy(tokensPerSecond, Duration.ofSeconds(1))
                .initialTokens(tokensPerSecond)   // pre-fill to avoid cold-start denial
                .build()
            : Bandwidth.builder()
                .capacity(tokensPerSecond)
                .refillIntervally(tokensPerSecond, Duration.ofSeconds(1))
                .initialTokens(tokensPerSecond)   // pre-fill to avoid cold-start denial
                .build();
        return Bucket.builder().addLimit(bandwidth).build();
    }
}
