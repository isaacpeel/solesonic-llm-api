package com.solesonic.api.pipeline;

import com.solesonic.model.pipeline.PipelineRunSummary;
import com.solesonic.scope.UserRequestContext;
import com.solesonic.service.pipeline.PipelineRunProgressService;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.List;
import java.util.UUID;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class PipelineRunControllerTest {

    /**
     * As in production: the caller is on the request, and the security context holds nobody.
     */
    @Test
    void theStatusIsReadAsTheCallerOfTheRequest_andNeverCached() throws Exception {
        UUID user = UUID.randomUUID();
        UUID card = UUID.randomUUID();
        UserRequestContext userRequestContext = new UserRequestContext();
        userRequestContext.setUserId(user);
        PipelineRunProgressService progress = mock(PipelineRunProgressService.class);
        when(progress.latest(card, user, "user-token")).thenReturn(new PipelineRunSummary(card, null, null, 1, "solesonic-agents",
                80, "running", 40, "Testing", List.of(), List.of(), "main", "abc", "url", null, null, null));
        Jwt jwt = Jwt.withTokenValue("user-token").header("alg", "none").subject(user.toString()).build();
        MockMvc mockMvc = MockMvcBuilders.standaloneSetup(new PipelineRunController(progress, userRequestContext)).build();

        mockMvc.perform(get("/pipeline-runs/{id}/metadata", card).principal(new JwtAuthenticationToken(jwt)))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.pipelineRunId").value(card.toString()))
                .andExpect(jsonPath("$.repositoryId").value(1))
                .andExpect(jsonPath("$.state").value("running"));
    }
}
