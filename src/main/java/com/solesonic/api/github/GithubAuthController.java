package com.solesonic.api.github;

import com.solesonic.model.github.auth.GithubAuthLinkResponse;
import com.solesonic.model.github.auth.GithubConnectionStatus;
import com.solesonic.service.github.GithubAuthService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/github")
public class GithubAuthController {
    private final GithubAuthService githubAuthService;

    public GithubAuthController(GithubAuthService githubAuthService) {
        this.githubAuthService = githubAuthService;
    }

    @GetMapping("/auth/uri")
    public ResponseEntity<GithubAuthLinkResponse> authUri() {
        return ResponseEntity.ok(new GithubAuthLinkResponse(githubAuthService.authUri()));
    }

    @GetMapping("/auth/callback")
    public ResponseEntity<Void> callback(@RequestParam String code, @RequestParam String state) {
        githubAuthService.callback(code, state);

        return ResponseEntity.noContent().build();
    }

    @GetMapping("/auth/connection")
    public ResponseEntity<GithubConnectionStatus> connection() {
        return ResponseEntity.ok(githubAuthService.connection());
    }

    @PostMapping("/auth/revoke")
    public ResponseEntity<Void> revoke() {
        githubAuthService.revoke();

        return ResponseEntity.noContent().build();
    }
}
