package com.example.router.ratelimit;

import com.example.router.model.VendorType;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import java.util.EnumSet;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties(prefix = "router.rate-limiter")
public record RateLimiterProperties(
    /** RPS limit per vendor (e.g. V1: 100, V2: 200). */
    @NotNull Map<@NotNull VendorType, @NotNull @Positive Integer> rps
) {
    public RateLimiterProperties {
        rps = rps == null ? Map.of() : Map.copyOf(rps);
    }

    @AssertTrue(message = "router.rate-limiter.rps must define a rate for every vendor")
    public boolean isAllVendorRatesConfigured() {
        return EnumSet.allOf(VendorType.class).stream().allMatch(vendor -> rps.containsKey(vendor));
    }
}
