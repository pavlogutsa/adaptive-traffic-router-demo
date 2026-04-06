package com.example.emulator.api;

import com.example.emulator.EmulatorConfig;
import com.example.emulator.EmulatorState;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Control plane for tests and Gatling simulations.
 * Allows callers to change emulator behaviour at runtime and reset it to defaults.
 */
@RestController
@RequestMapping("/control")
public class ControlController {

    private static final Logger log = LoggerFactory.getLogger(ControlController.class);

    private final EmulatorState state;

    public ControlController(EmulatorState state) {
        this.state = state;
    }

    @GetMapping("/config")
    public EmulatorConfig getConfig() {
        return state.get();
    }

    @PostMapping("/config")
    public ResponseEntity<EmulatorConfig> setConfig(@RequestBody EmulatorConfig config) {
        if (config.errorRate() < 0.0 || config.errorRate() > 1.0) {
            return ResponseEntity.badRequest().build();
        }
        if (config.latencyMs() < 0) {
            return ResponseEntity.badRequest().build();
        }
        log.info("Emulator config updated: {}", config);
        state.set(config);
        return ResponseEntity.ok(state.get());
    }

    @PostMapping("/reset")
    public EmulatorConfig reset() {
        log.info("Emulator config reset to defaults");
        state.reset();
        return state.get();
    }
}
