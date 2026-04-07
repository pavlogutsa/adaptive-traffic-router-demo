package com.example.router.api;

import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class GlobalExceptionHandlerTest {

    @RestController
    static class ThrowingController {
        @GetMapping("/probe/error")
        void boom() {
            throw new IllegalStateException("expected failure");
        }
    }

    @Test
    void handleUnexpected_returns500ProblemDetailWithoutLeakingMessage() throws Exception {
        MockMvc mockMvc = MockMvcBuilders
            .standaloneSetup(new ThrowingController())
            .setControllerAdvice(new GlobalExceptionHandler())
            .build();

        mockMvc.perform(get("/probe/error"))
            .andExpect(status().isInternalServerError())
            .andExpect(jsonPath("$.type").value("urn:adaptive-traffic-router:error:router_internal_error"))
            .andExpect(jsonPath("$.title").value("Internal Server Error"))
            .andExpect(jsonPath("$.detail").value("Unexpected internal error"))
            .andExpect(jsonPath("$.errorCode").value("ROUTER_INTERNAL_ERROR"))
            .andExpect(jsonPath("$.status").value(500));
    }
}
