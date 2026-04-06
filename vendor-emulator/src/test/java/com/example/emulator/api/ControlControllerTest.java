package com.example.emulator.api;

import com.example.emulator.EmulatorConfig;
import com.example.emulator.EmulatorMetricsRegistry;
import com.example.emulator.EmulatorProperties;
import com.example.emulator.EmulatorState;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(ControlController.class)
class ControlControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @MockBean
    private EmulatorState state;

    // WebMvcTest loads VendorController too; these beans satisfy its constructor.
    @MockBean
    private EmulatorMetricsRegistry metrics;

    @MockBean
    private EmulatorProperties properties;

    @Test
    void getConfig_returnsCurrentConfig() throws Exception {
        EmulatorConfig config = new EmulatorConfig(10, 0.0, 500, true);
        when(state.get()).thenReturn(config);

        String json = mockMvc.perform(get("/control/config"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        EmulatorConfig parsed = objectMapper.readValue(json, EmulatorConfig.class);
        assertThat(parsed.latencyMs()).isEqualTo(10);
    }

    @Test
    void setConfig_validBody_updatesAndReturnsConfig() throws Exception {
        EmulatorConfig config = new EmulatorConfig(50, 0.1, 503, true);
        when(state.get()).thenReturn(config);

        mockMvc.perform(post("/control/config")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(config)))
                .andExpect(status().isOk());

        verify(state).set(config);
    }

    @Test
    void setConfig_negativeLatency_returns400() throws Exception {
        String json = """
                {"latencyMs":-1,"errorRate":0.0,"errorStatusCode":500,"payloadValid":true}
                """;
        mockMvc.perform(post("/control/config")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json))
                .andExpect(status().isBadRequest());
    }

    @Test
    void setConfig_errorRateAbove1_returns400() throws Exception {
        String json = """
                {"latencyMs":0,"errorRate":1.5,"errorStatusCode":500,"payloadValid":true}
                """;
        mockMvc.perform(post("/control/config")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json))
                .andExpect(status().isBadRequest());
    }

    @Test
    void reset_resetsStateAndReturnsDefaults() throws Exception {
        EmulatorConfig defaults = EmulatorConfig.defaults();
        when(state.get()).thenReturn(defaults);

        String json = mockMvc.perform(post("/control/reset"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        verify(state).reset();
        EmulatorConfig parsed = objectMapper.readValue(json, EmulatorConfig.class);
        assertThat(parsed.latencyMs()).isEqualTo(0);
        assertThat(parsed.errorRate()).isEqualTo(0.0);
        assertThat(parsed.payloadValid()).isTrue();
    }
}
