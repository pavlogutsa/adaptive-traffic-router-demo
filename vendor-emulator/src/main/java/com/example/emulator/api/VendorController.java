package com.example.emulator.api;

import com.example.emulator.EmulatorConfig;
import com.example.emulator.EmulatorMetricsRegistry;
import com.example.emulator.EmulatorProperties;
import com.example.emulator.EmulatorState;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Simulates the downstream vendor HTTP API.
 *
 * <p>Behaviour is driven by the live {@link EmulatorState}:
 * <ul>
 *   <li>{@code latencyMs} — artificial delay applied via {@code Thread.sleep} before responding</li>
 *   <li>{@code errorRate} — fraction of requests (0.0–1.0) that return an HTTP error</li>
 *   <li>{@code payloadValid} — when {@code false} the success body carries {@code valid:false}</li>
 * </ul>
 *
 * <p>Response shapes are intentionally identical to the former embedded emulator so the
 * routing service's {@code DownstreamClientSupport} response parsing is unchanged.
 */
@RestController
@RequestMapping("/")
public class VendorController {

    private static final Logger log = LoggerFactory.getLogger(VendorController.class);

    private final EmulatorState state;
    private final EmulatorMetricsRegistry metrics;
    private final String vendorLabel;

    public VendorController(EmulatorState state, EmulatorMetricsRegistry metrics, EmulatorProperties properties) {
        this.state = state;
        this.metrics = metrics;
        this.vendorLabel = "vendor-" + properties.vendorName().toLowerCase();
    }

    @PostMapping
    public ResponseEntity<Map<String, Object>> handle(
            @RequestBody(required = false) Map<String, Object> body) {

        EmulatorConfig config = state.get();
        metrics.recordRequest();

        applyLatency(config.latencyMs());

        if (config.errorRate() > 0.0 && ThreadLocalRandom.current().nextDouble() < config.errorRate()) {
            metrics.recordInjectedError();
            int errStatus = HttpStatus.resolve(config.errorStatusCode()) != null
                    && HttpStatus.resolve(config.errorStatusCode()).isError()
                    ? config.errorStatusCode()
                    : 500;
            log.debug("Emulator {} returning simulated error HTTP {}", vendorLabel, errStatus);
            return ResponseEntity.status(errStatus)
                    .body(Map.of("error", "simulated error", "vendor", vendorLabel));
        }

        Map<String, Object> responseBody = config.payloadValid()
                ? Map.of("message", vendorLabel, "valid", true)
                : Map.of("message", vendorLabel, "valid", false);

        return ResponseEntity.ok(responseBody);
    }

    private void applyLatency(int latencyMs) {
        if (latencyMs <= 0) return;
        try {
            log.debug("Emulator {} applying {}ms latency", vendorLabel, latencyMs);
            Thread.sleep(latencyMs);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
