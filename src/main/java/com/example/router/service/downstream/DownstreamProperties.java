package com.example.router.service.downstream;

import java.util.HashMap;
import java.util.Map;
import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

import com.example.router.model.VendorType;

@Data
@ConfigurationProperties(prefix = "router.downstream")
public class DownstreamProperties {
    private int timeoutMs = 500;
    private int connectTimeoutMs = 200;
    private int maxConnections = 200;
    private Map<VendorType, VendorConfig> vendors = new HashMap<>();

    @Data
    public static class VendorConfig {
        private String baseUrl;
    }
}
