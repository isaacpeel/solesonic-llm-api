package com.solesonic.api.pipeline;

import com.solesonic.model.pipeline.PipelineRunSummary;
import com.solesonic.scope.UserRequestContext;
import com.solesonic.service.pipeline.PipelineRunProgressService;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.security.oauth2.jwt.Jwt;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class PipelineRunControllerTest {

    @Test
    void theStatusIsReadAsTheCaller_andNeverCached() {
        UUID user = UUID.randomUUID();
        UUID card = UUID.randomUUID();
        UserRequestContext userRequestContext = new UserRequestContext();
        userRequestContext.setUserId(user);
        PipelineRunProgressService progress = mock(PipelineRunProgressService.class);
        PipelineRunSummary summary = new PipelineRunSummary(card, null, null, "solesonic-agents", 80, "running", 40, "Testing",
                List.of(), "main", "abc", "url", null, null);
        when(progress.latest(card, user, "user-token")).thenReturn(summary);

        ResponseEntity<PipelineRunSummary> response = new PipelineRunController(progress, userRequestContext)
                .metadata(card, Jwt.withTokenValue("user-token").header("alg", "none").subject(user.toString()).build());

        assertThat(response.getBody()).isEqualTo(summary);
        assertThat(response.getHeaders().getCacheControl()).isEqualTo("no-store");
    }
}
