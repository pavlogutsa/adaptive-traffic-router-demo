package com.example.emulator;

import org.springframework.stereotype.Component;

/**
 * Thread-safe holder for the emulator's current {@link EmulatorConfig}.
 * Volatile write is sufficient because the record is immutable — readers
 * always see either the old or the new config, never a partially written one.
 */
@Component
public class EmulatorState {

    private volatile EmulatorConfig config = EmulatorConfig.defaults();

    public EmulatorConfig get() {
        return config;
    }

    public void set(EmulatorConfig config) {
        this.config = config;
    }

    public void reset() {
        this.config = EmulatorConfig.defaults();
    }
}
