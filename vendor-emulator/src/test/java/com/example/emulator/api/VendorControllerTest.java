package com.example.emulator.api;

import com.example.emulator.EmulatorConfig;
import com.example.emulator.EmulatorMetricsRegistry;
import com.example.emulator.EmulatorProperties;
import com.example.emulator.EmulatorState;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(VendorController.class)
class VendorControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @MockBean
    private EmulatorState state;

    @MockBean
    private EmulatorMetricsRegistry metrics;

    @MockBean
    private EmulatorProperties properties;

    @BeforeEach
    void setUp() {
        when(properties.vendorName()).thenReturn("V1");
        when(state.get()).thenReturn(EmulatorConfig.defaults());
    }

    @Test
    void defaultConfig_returns200WithValidPayload() throws Exception {
        String json = mockMvc.perform(post("/")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        @SuppressWarnings("unchecked")
        Map<String, Object> body = objectMapper.readValue(json, Map.class);
        assertThat(body).containsEntry("message", "vendor-v1");
        assertThat(body).containsEntry("valid", true);
    }

    @Test
    void errorRate1_alwaysReturnsError() throws Exception {
        when(state.get()).thenReturn(new EmulatorConfig(0, 1.0, 503, true));

        mockMvc.perform(post("/")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isServiceUnavailable());
    }

    @Test
    void errorRate0_neverReturnsError() throws Exception {
        when(state.get()).thenReturn(new EmulatorConfig(0, 0.0, 500, true));

        for (int i = 0; i < 10; i++) {
            mockMvc.perform(post("/")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{}"))
                    .andExpect(status().isOk());
        }
    }

    @Test
    void payloadInvalid_returns200WithValidFalse() throws Exception {
        when(state.get()).thenReturn(new EmulatorConfig(0, 0.0, 500, false));

        String json = mockMvc.perform(post("/")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        @SuppressWarnings("unchecked")
        Map<String, Object> body = objectMapper.readValue(json, Map.class);
        assertThat(body).containsEntry("valid", false);
    }

    @Test
    void errorStatusCode500_usedWhenErrorRateTriggered() throws Exception {
        when(state.get()).thenReturn(new EmulatorConfig(0, 1.0, 500, true));

        mockMvc.perform(post("/")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isInternalServerError());
    }

    @Test
    void nonErrorStatusCodeInErrorConfig_fallsBackTo500() throws Exception {
        // errorStatusCode=200 is not an error code; emulator must fall back to 500
        when(state.get()).thenReturn(new EmulatorConfig(0, 1.0, 200, true));

        mockMvc.perform(post("/")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isInternalServerError());
    }

    @Test
    void everyRequest_recordsRequestMetric() throws Exception {
        mockMvc.perform(post("/")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isOk());

        verify(metrics, atLeastOnce()).recordRequest();
    }

    @Test
    void injectedError_recordsErrorMetric() throws Exception {
        when(state.get()).thenReturn(new EmulatorConfig(0, 1.0, 500, true));

        mockMvc.perform(post("/")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isInternalServerError());

        verify(metrics).recordInjectedError();
    }

    @Test
    void successResponse_doesNotRecordErrorMetric() throws Exception {
        mockMvc.perform(post("/")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isOk());

        verify(metrics, never()).recordInjectedError();
    }
}
