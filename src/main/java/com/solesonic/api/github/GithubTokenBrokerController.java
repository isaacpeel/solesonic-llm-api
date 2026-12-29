package com.solesonic.api.github;

import com.solesonic.model.github.broker.GithubTokenExchange;
import com.solesonic.model.github.broker.GithubTokenResponse;
import com.solesonic.service.github.GithubTokenService;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Hands the MCP server a user's short-lived GitHub access token. The refresh token never leaves this application.
 */
@RestController
@RequestMapping("/broker/github")
public class GithubTokenBrokerController {
    private final GithubTokenService githubTokenService;

    public GithubTokenBrokerController(GithubTokenService githubTokenService) {
        this.githubTokenService = githubTokenService;
    }

    @PostMapping("/token")
    @PreAuthorize("@brokerAccess.mayMint(authentication, #request.subjectToken(), 'github')")
    public ResponseEntity<GithubTokenResponse> token(@Validated @RequestBody GithubTokenExchange request) {
        return ResponseEntity.ok(githubTokenService.mintToken(request.subjectToken()));
    }
}
