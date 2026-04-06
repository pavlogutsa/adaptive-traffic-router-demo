package com.example.router.ratelimit;

import com.example.router.model.ServiceType;
import com.example.router.model.VendorType;
import java.util.HashMap;
import java.util.Map;
import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

@Data
@ConfigurationProperties(prefix = "router.rate-limiter")
public class RateLimiterProperties {
    private Map<VendorType, Map<ServiceType, Integer>> rps = new HashMap<>();
}
