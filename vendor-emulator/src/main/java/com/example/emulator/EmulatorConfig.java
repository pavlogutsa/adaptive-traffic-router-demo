package com.example.emulator;

/**
 * Immutable snapshot of the emulator's current behaviour settings.
 *
 * @param latencyMs       artificial delay applied before every response (ms)
 * @param errorRate       fraction of requests that return an HTTP error (0.0–1.0)
 * @param errorStatusCode HTTP status code used when an error is injected
 * @param payloadValid    when {@code false} the success body carries {@code valid:false}
 */
public record EmulatorConfig(int latencyMs, double errorRate, int errorStatusCode, boolean payloadValid) {

    public static EmulatorConfig defaults() {
        return new EmulatorConfig(0, 0.0, 500, true);
    }
}
