package com.example.router.service.downstream;

import com.example.router.model.VendorType;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.availability.AvailabilityChangeEvent;
import org.springframework.boot.availability.ReadinessState;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;
import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.HealthIndicator;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;

/**
 * Probes each downstream vendor on startup, warms the shared Netty connection pool,
 * and gates the application's readiness state until all vendors are reachable.
 *
 * Spring Boot exposes readiness at /actuator/health/readiness.
 * Docker Compose condition: service_healthy already checks /actuator/health,
 * and the readiness group is configured to include this indicator.
 *
 * Health check calls (polled repeatedly by Docker/k8s) only read from the in-memory
 * vendorStatus map — they never make network calls.
 */
@Component("vendorConnectivity")
public class VendorConnectivityHealthIndicator implements HealthIndicator {

    private static final Logger log = LoggerFactory.getLogger(VendorConnectivityHealthIndicator.class);

    private final WebClient.Builder webClientBuilder;
    private final DownstreamProperties properties;
    private final ApplicationEventPublisher eventPublisher;

    private final Map<VendorType, String> vendorStatus = new ConcurrentHashMap<>();

    public VendorConnectivityHealthIndicator(
            WebClient.Builder webClientBuilder,
            DownstreamProperties properties,
            ApplicationEventPublisher eventPublisher) {
        this.webClientBuilder = webClientBuilder;
        this.properties = properties;
        this.eventPublisher = eventPublisher;
        for (VendorType v : VendorType.values()) {
            vendorStatus.put(v, "PENDING");
        }
    }

    @EventListener(ApplicationReadyEvent.class)
    public void probe(ApplicationReadyEvent event) {
        boolean allUp = true;

        for (VendorType vendor : VendorType.values()) {
            DownstreamProperties.VendorConfig config = properties.getVendors().get(vendor);
            if (config == null) {
                vendorStatus.put(vendor, "NO_CONFIG");
                allUp = false;
                continue;
            }
            String url = config.getBaseUrl() + "/actuator/health";
            try {
                webClientBuilder.build()
                        .get()
                        .uri(url)
                        .retrieve()
                        .bodyToMono(String.class)
                        .block(Duration.ofSeconds(5));
                vendorStatus.put(vendor, "UP");
                log.info("Vendor connectivity probe OK: {} → {}", vendor, url);
            } catch (Exception e) {
                vendorStatus.put(vendor, "DOWN");
                allUp = false;
                log.warn("Vendor connectivity probe FAILED: {} → {}: {}", vendor, url, e.getMessage());
            }
        }

        if (!allUp) {
            log.error("One or more vendor probes failed — marking application as REFUSING_TRAFFIC");
            AvailabilityChangeEvent.publish(eventPublisher, event.getApplicationContext(),
                    ReadinessState.REFUSING_TRAFFIC);
        }
    }

    @Override
    public Health health() {
        boolean anyDown = vendorStatus.values().stream()
                .anyMatch(s -> !s.equals("UP"));

        Map<String, String> details = new LinkedHashMap<>();
        vendorStatus.forEach((vendor, status) -> details.put(vendor.name(), status));

        return anyDown
                ? Health.down().withDetails(details).build()
                : Health.up().withDetails(details).build();
    }
}
