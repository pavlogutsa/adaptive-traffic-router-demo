package com.example.router.ratelimit;

import com.example.router.metrics.MetricTags;
import com.example.router.model.VendorType;
import io.github.bucket4j.Bandwidth;
import io.github.bucket4j.Bucket;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.PostConstruct;
import java.time.Duration;
import java.util.EnumMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * Fixed in-memory rate limiter per vendor.
 * RPS limits are configured via router.rate-limiter.rps in application.yml.
 *
 * <p>Active when {@code router.adaptive-rate-limiter.enabled=false} (the default).
 */
@Component
@ConditionalOnProperty(name = "router.adaptive-rate-limiter.enabled", havingValue = "false", matchIfMissing = true)
@RequiredArgsConstructor
public class FixedRateLimiterService implements RateLimiterService {

    public static final String METRIC_TOKEN_ALLOWED = "token_allowed_total";
    public static final String METRIC_TOKEN_DENIED  = "token_denied_total";

    private final MeterRegistry meterRegistry;
    private final RateLimiterProperties rateLimiterProperties;

    private final Map<VendorType, Bucket>  buckets         = new EnumMap<>(VendorType.class);
    private final Map<VendorType, Counter> allowedCounters = new EnumMap<>(VendorType.class);
    private final Map<VendorType, Counter> deniedCounters  = new EnumMap<>(VendorType.class);
    private final Map<VendorType, AtomicInteger> configuredRates = new EnumMap<>(VendorType.class);

    @PostConstruct
    void init() {
        for (VendorType vendor : VendorType.values()) {
            int rps = rateLimiterProperties.rps().get(vendor);
            buckets.put(vendor, buildBucket(rps));
            AtomicInteger configuredRate = new AtomicInteger(rps);
            configuredRates.put(vendor, configuredRate);
            allowedCounters.put(vendor, Counter.builder(METRIC_TOKEN_ALLOWED)
                .tag(MetricTags.VENDOR, vendor.name())
                .register(meterRegistry));
            deniedCounters.put(vendor, Counter.builder(METRIC_TOKEN_DENIED)
                .tag(MetricTags.VENDOR, vendor.name())
                .register(meterRegistry));
            Gauge.builder(RateLimiterService.METRIC_ADMISSION_LIMIT_CURRENT, configuredRate, AtomicInteger::get)
                .tag(MetricTags.VENDOR, vendor.name())
                .description("Current admission-control ceiling (RPS)")
                .register(meterRegistry);
        }
    }

    @Override
    public boolean tryConsume(VendorType vendor) {
        boolean allowed = buckets.get(vendor).tryConsume(1);
        if (allowed) {
            allowedCounters.get(vendor).increment();
        } else {
            deniedCounters.get(vendor).increment();
        }
        return allowed;
    }

    /** Package-private for tests. Continuous greedy refill for both classes. */
    static Bucket buildBucket(int tokensPerSecond) {
        return Bucket.builder()
            .addLimit(Bandwidth.builder()
                .capacity(tokensPerSecond)
                .refillGreedy(tokensPerSecond, Duration.ofSeconds(1))
                .initialTokens(tokensPerSecond)
                .build())
            .build();
    }
}
