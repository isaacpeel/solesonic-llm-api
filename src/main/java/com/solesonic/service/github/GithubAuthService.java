package com.solesonic.service.github;

import com.solesonic.exception.github.GithubException;
import com.solesonic.exception.github.GithubException.Failure;
import com.solesonic.model.github.auth.GithubAccessToken;
import com.solesonic.model.github.auth.GithubConnection;
import com.solesonic.model.github.auth.GithubConnectionStatus;
import com.solesonic.repository.github.GithubConnectionRepository;
import com.solesonic.scope.UserRequestContext;
import com.solesonic.service.github.GithubOauthStateStore.Consent;
import com.solesonic.service.github.GithubOauthStateStore.IssuedState;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.util.UriComponentsBuilder;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.UUID;

/**
 * Connects and disconnects the calling user's GitHub account.
 */
@Service
public class GithubAuthService {
    private static final Logger log = LoggerFactory.getLogger(GithubAuthService.class);

    static final String SCOPE = "repo";

    private final UserRequestContext userRequestContext;
    private final GithubOauthStateStore githubOauthStateStore;
    private final GithubOauthClient githubOauthClient;
    private final GithubTokenService githubTokenService;
    private final GithubConnectionRepository githubConnectionRepository;
    private final String oauthBaseUri;
    private final String clientId;
    private final String callbackUri;

    public GithubAuthService(UserRequestContext userRequestContext,
                             GithubOauthStateStore githubOauthStateStore,
                             GithubOauthClient githubOauthClient,
                             GithubTokenService githubTokenService,
                             GithubConnectionRepository githubConnectionRepository,
                             @Value("${github.oauth.base-uri}") String oauthBaseUri,
                             @Value("${github.oauth.client-id}") String clientId,
                             @Value("${github.api.auth.callback.uri}") String callbackUri) {
        this.userRequestContext = userRequestContext;
        this.githubOauthStateStore = githubOauthStateStore;
        this.githubOauthClient = githubOauthClient;
        this.githubTokenService = githubTokenService;
        this.githubConnectionRepository = githubConnectionRepository;
        this.oauthBaseUri = oauthBaseUri;
        this.clientId = clientId;
        this.callbackUri = callbackUri;
    }

    public String authUri() {
        IssuedState issuedState = githubOauthStateStore.issue(userRequestContext.getUserId());

        return UriComponentsBuilder.fromUriString(oauthBaseUri)
                .path("/authorize")
                .queryParam("client_id", clientId)
                .queryParam("redirect_uri", callbackUri)
                .queryParam("scope", SCOPE)
                .queryParam("state", issuedState.state())
                .queryParam("code_challenge", challenge(issuedState.codeVerifier()))
                .queryParam("code_challenge_method", "S256")
                .encode()
                .build()
                .toUriString();
    }

    /**
     * Accepts a code only with a state issued to this same user. Otherwise a crafted link could attach someone
     * else's GitHub account to the user who opens it.
     */
    public void callback(String code, String state) {
        UUID userId = userRequestContext.getUserId();

        Consent consent = githubOauthStateStore.take(state)
                .filter(issued -> issued.userId().equals(userId))
                .orElseThrow(() -> new GithubException(Failure.RECONNECT_REQUIRED,
                        "Callback without a valid state for user " + userId));

        GithubAccessToken token = githubOauthClient.exchange(code, consent.codeVerifier(), callbackUri);
        String login = githubOauthClient.login(token.accessToken());

        githubConnectionRepository.save(new GithubConnection(userId, login, token));

        log.info("Connected a GitHub account for user {}", userId);
    }

    public GithubConnectionStatus connection() {
        UUID userId = userRequestContext.getUserId();

        if (githubConnectionRepository.find(userId).isEmpty()) {
            return new GithubConnectionStatus(false, null);
        }

        String accessToken = githubTokenService.accessToken(userId).accessToken();

        return new GithubConnectionStatus(true, githubOauthClient.login(accessToken));
    }

    /**
     * Deletes the grant at GitHub, then the stored token. When GitHub can't be asked, both stay, so the user can try
     * again.
     */
    public void revoke() {
        UUID userId = userRequestContext.getUserId();

        if (githubConnectionRepository.find(userId).isEmpty()) {
            return;
        }

        try {
            githubOauthClient.deleteGrant(githubTokenService.accessToken(userId).accessToken());
        } catch (GithubException githubException) {
            if (githubException.failure() != Failure.RECONNECT_REQUIRED) {
                throw githubException;
            }

            log.info("The GitHub grant of user {} was already gone", userId);
        }

        githubConnectionRepository.delete(userId);

        log.info("Disconnected the GitHub account of user {}", userId);
    }

    static String challenge(String codeVerifier) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(codeVerifier.getBytes(StandardCharsets.US_ASCII));

            return Base64.getUrlEncoder().withoutPadding().encodeToString(digest);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
