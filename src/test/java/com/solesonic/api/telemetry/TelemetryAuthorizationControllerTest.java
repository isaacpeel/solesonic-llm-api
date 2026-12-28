package com.solesonic.api.telemetry;

import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class TelemetryAuthorizationControllerTest {
    private final MockMvc mockMvc = MockMvcBuilders.standaloneSetup(new TelemetryAuthorizationController()).build();

    @Test
    void answersNoContentOnceThroughTheSecurityChain() throws Exception {
        mockMvc.perform(get(TelemetryAuthorizationController.PATH))
                .andExpect(status().isNoContent())
                .andExpect(content().string(""));
    }
}
