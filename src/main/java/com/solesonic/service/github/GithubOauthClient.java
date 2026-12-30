package com.solesonic.service.github;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.solesonic.exception.github.GithubException;
import com.solesonic.exception.github.GithubException.Failure;
import com.solesonic.model.github.auth.GithubAccessToken;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.reactive.function.BodyInserters;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.reactive.function.client.WebClient.RequestHeadersSpec;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

import java.time.Clock;
import java.time.Duration;
import java.util.Map;
import java.util.Set;

import static com.solesonic.config.github.GithubClientConfig.GITHUB_API_WEB_CLIENT;
import static com.solesonic.config.github.GithubClientConfig.GITHUB_OAUTH_WEB_CLIENT;
import static org.springframework.http.HttpStatus.UNAUTHORIZED;

/**
 * The GitHub calls behind a user's connection. Every failure is a {@link GithubException}, and none carries a token
 * or GitHub's own text.
 */
@Component
public class GithubOauthClient {
    /**
     * Short, because the MCP server's reads must answer within 5 seconds and may have to wait for a refresh.
     */
    static final Duration TIMEOUT = Duration.ofSeconds(3);

    /**
     * This application is set up wrongly at GitHub. Nothing the user does helps.
     */
    private static final Set<String> SETUP_ERRORS = Set.of("incorrect_client_credentials", "redirect_uri_mismatch",
            "unsupported_grant_type");
    private static final Set<String> GRANT_ERRORS = Set.of("bad_refresh_token", "bad_verification_code");

    @JsonIgnoreProperties(ignoreUnknown = true)
    record GithubUser(String login) {
    }

    private record Reply(int status, HttpHeaders headers, String body) {
        boolean ok() {
            return status >= 200 && status < 300;
        }

        boolean rateLimited() {
            return status == 429 || (status == 403
                    && ("0".equals(headers.getFirst("x-ratelimit-remaining")) || headers.containsHeader("retry-after")));
        }
    }

    private final WebClient oauthWebClient;
    private final WebClient apiWebClient;
    private final JsonMapper jsonMapper;
    private final Clock clock;
    private final String clientId;
    private final String clientSecret;

    public GithubOauthClient(@Qualifier(GITHUB_OAUTH_WEB_CLIENT) WebClient oauthWebClient,
                             @Qualifier(GITHUB_API_WEB_CLIENT) WebClient apiWebClient,
                             JsonMapper jsonMapper,
                             Clock clock,
                             @Value("${github.oauth.client-id}") String clientId,
                             @Value("${github.oauth.client-secret}") String clientSecret) {
        this.oauthWebClient = oauthWebClient;
        this.apiWebClient = apiWebClient;
        this.jsonMapper = jsonMapper;
        this.clock = clock;
        this.clientId = clientId;
        this.clientSecret = clientSecret;
    }

    public GithubAccessToken exchange(String code, String codeVerifier, String redirectUri) {
        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("code", code);
        form.add("code_verifier", codeVerifier);
        form.add("redirect_uri", redirectUri);

        return token("code exchange", form);
    }

    /**
     * Uses the refresh token up: from here on only the returned tokens work.
     */
    public GithubAccessToken refresh(String refreshToken) {
        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("grant_type", "refresh_token");
        form.add("refresh_token", refreshToken);

        return token("token refresh", form);
    }

    /**
     * The body's {@code error} field decides, since GitHub doesn't document the status of a token error.
     */
    private GithubAccessToken token(String call, MultiValueMap<String, String> form) {
        form.add("client_id", clientId);
        form.add("client_secret", clientSecret);

        Reply reply = send(call, oauthWebClient.post().uri("/access_token").body(BodyInserters.fromFormData(form)));
        GithubAccessToken token = read(call, reply, GithubAccessToken.class);

        if (StringUtils.isNotEmpty(token.error())) {
            Failure failure = SETUP_ERRORS.contains(token.error()) ? Failure.INTERNAL
                    : GRANT_ERRORS.contains(token.error()) ? Failure.RECONNECT_REQUIRED
                    : Failure.UPSTREAM_UNAVAILABLE;

            throw new GithubException(failure, call + " refused: " + token.error());
        }

        if (!reply.ok() || StringUtils.isEmpty(token.accessToken())) {
            throw new GithubException(Failure.UPSTREAM_UNAVAILABLE, call + " answered " + reply.status() + " without a token");
        }

        if (StringUtils.isEmpty(token.refreshToken()) || token.expiresIn() == null) {
            throw new GithubException(Failure.INTERNAL,
                    call + " gave a token that doesn't expire: turn on \"Expire user access tokens\" for the OAuth App");
        }

        return token.issuedAt(clock.instant());
    }

    public String login(String accessToken) {
        String call = "user lookup";
        Reply reply = send(call, apiWebClient.get().uri("/user").headers(headers -> headers.setBearerAuth(accessToken)));

        if (reply.status() == UNAUTHORIZED.value()) {
            throw new GithubException(Failure.RECONNECT_REQUIRED, call + " refused the token");
        }

        requireOk(call, reply);

        String login = read(call, reply, GithubUser.class).login();

        if (StringUtils.isEmpty(login)) {
            throw new GithubException(Failure.UPSTREAM_UNAVAILABLE, call + " answered without a login");
        }

        return login;
    }

    /**
     * Deletes this application's grant and every token it gave for the user. A grant that is already gone counts as
     * deleted.
     */
    public void deleteGrant(String accessToken) {
        String call = "grant deletion";
        Reply reply = send(call, apiWebClient.method(HttpMethod.DELETE)
                .uri("/applications/{clientId}/grant", clientId)
                .headers(headers -> headers.setBasicAuth(clientId, clientSecret))
                .bodyValue(Map.of("access_token", accessToken)));

        if (reply.status() == 404 || reply.status() == 422) {
            return;
        }

        requireOk(call, reply);
    }

    private static void requireOk(String call, Reply reply) {
        if (reply.ok()) {
            return;
        }

        throw new GithubException(reply.rateLimited() ? Failure.RATE_LIMITED : Failure.UPSTREAM_UNAVAILABLE,
                call + " answered " + reply.status());
    }

    private Reply send(String call, RequestHeadersSpec<?> request) {
        Reply reply = request
                .exchangeToMono(response -> response.bodyToMono(String.class)
                        .defaultIfEmpty("")
                        .map(body -> new Reply(response.statusCode().value(), response.headers().asHttpHeaders(), body)))
                .timeout(TIMEOUT)
                .onErrorMap(error -> new GithubException(Failure.UPSTREAM_UNAVAILABLE,
                        call + " failed: " + error.getClass().getSimpleName()))
                .block();

        if (reply == null) {
            throw new GithubException(Failure.UPSTREAM_UNAVAILABLE, call + " gave no answer");
        }

        return reply;
    }

    private <T> T read(String call, Reply reply, Class<T> type) {
        T value = null;

        try {
            value = jsonMapper.readValue(reply.body(), type);
        } catch (JacksonException unreadable) {
            //Not chained: Jackson's message quotes the body, which may hold a token.
        }

        if (value == null) {
            throw new GithubException(Failure.UPSTREAM_UNAVAILABLE, call + " answered " + reply.status() + " with no readable JSON");
        }

        return value;
    }
}
