package com.example.emulator;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class EmulatorStateTest {

    @Test
    void get_returnsDefaults_initially() {
        EmulatorState state = new EmulatorState();
        EmulatorConfig config = state.get();
        assertThat(config.latencyMs()).isEqualTo(0);
        assertThat(config.errorRate()).isEqualTo(0.0);
        assertThat(config.errorStatusCode()).isEqualTo(500);
        assertThat(config.payloadValid()).isTrue();
    }

    @Test
    void set_updatesStoredConfig() {
        EmulatorState state = new EmulatorState();
        EmulatorConfig updated = new EmulatorConfig(77, 0.3, 503, false);
        state.set(updated);
        assertThat(state.get().latencyMs()).isEqualTo(77);
        assertThat(state.get().errorRate()).isEqualTo(0.3);
    }

    @Test
    void reset_restoresToDefaults() {
        EmulatorState state = new EmulatorState();
        state.set(new EmulatorConfig(200, 0.5, 503, false));
        state.reset();
        EmulatorConfig after = state.get();
        assertThat(after.latencyMs()).isEqualTo(0);
        assertThat(after.errorRate()).isEqualTo(0.0);
        assertThat(after.payloadValid()).isTrue();
    }

    @Test
    void get_afterSet_returnsSameInstance() {
        EmulatorState state = new EmulatorState();
        EmulatorConfig config = new EmulatorConfig(10, 0.1, 500, true);
        state.set(config);
        assertThat(state.get()).isSameAs(config);
    }
}
