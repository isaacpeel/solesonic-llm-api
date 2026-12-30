package com.solesonic.api.github;

import com.solesonic.exception.github.GithubException;
import com.solesonic.exception.github.GithubException.Failure;
import com.solesonic.exception.handler.GithubExceptionHandler;
import com.solesonic.model.github.auth.GithubConnectionStatus;
import com.solesonic.service.github.GithubAuthService;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Whole bodies are compared, so a token added to any answer fails here.
 */
class GithubAuthControllerTest {

    private final GithubAuthService githubAuthService = mock(GithubAuthService.class);
    private final MockMvc mockMvc = MockMvcBuilders.standaloneSetup(new GithubAuthController(githubAuthService))
            .setControllerAdvice(new GithubExceptionHandler())
            .build();

    @Test
    void theLinkIsReturnedAsAUri() throws Exception {
        when(githubAuthService.authUri()).thenReturn("https://github.com/login/oauth/authorize?state=s");

        mockMvc.perform(get("/github/auth/uri")).andExpect(status().isOk())
                .andExpect(content().string("{\"uri\":\"https://github.com/login/oauth/authorize?state=s\"}"));
    }

    @Test
    void theCallbackAnswersWithoutABody() throws Exception {
        mockMvc.perform(get("/github/auth/callback").param("code", "c").param("state", "s"))
                .andExpect(status().isNoContent()).andExpect(content().string(""));

        verify(githubAuthService).callback("c", "s");
    }

    @Test
    void aCallbackWithoutAStateIsABadRequest() throws Exception {
        mockMvc.perform(get("/github/auth/callback").param("code", "c")).andExpect(status().isBadRequest());
    }

    @Test
    void theConnectionHoldsTheLoginAndNothingElse() throws Exception {
        when(githubAuthService.connection()).thenReturn(new GithubConnectionStatus(true, "octocat"));

        mockMvc.perform(get("/github/auth/connection")).andExpect(status().isOk())
                .andExpect(content().string("{\"connected\":true,\"login\":\"octocat\"}"));
    }

    @Test
    void aFailedDisconnectSaysTryAgain() throws Exception {
        doThrow(new GithubException(Failure.UPSTREAM_UNAVAILABLE, "timeout")).when(githubAuthService).revoke();

        mockMvc.perform(post("/github/auth/revoke")).andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("UPSTREAM_UNAVAILABLE"));
    }
}
