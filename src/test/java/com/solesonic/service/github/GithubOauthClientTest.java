package com.solesonic.service.github;

import com.solesonic.exception.github.GithubException;
import com.solesonic.exception.github.GithubException.Failure;
import com.solesonic.model.github.auth.GithubAccessToken;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatusCode;
import org.springframework.web.reactive.function.client.ClientRequest;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.ExchangeFunction;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

class GithubOauthClientTest {

    private static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");

    private final AtomicReference<ClientRequest> sent = new AtomicReference<>();

    private GithubOauthClient client(ExchangeFunction exchangeFunction) {
        WebClient webClient = WebClient.builder().baseUrl("https://github.test").exchangeFunction(request -> {
            sent.set(request);
            return exchangeFunction.exchange(request);
        }).build();

        return new GithubOauthClient(webClient, webClient, JsonMapper.builder().build(),
                Clock.fixed(NOW, ZoneOffset.UTC), "client-id", "client-secret");
    }

    private GithubOauthClient answering(int status, String body) {
        return client(_ -> Mono.just(ClientResponse.create(HttpStatusCode.valueOf(status)).body(body).build()));
    }

    private static Failure failureOf(ThrowingCallable call) {
        GithubException githubException = catchThrowableOfType(GithubException.class, call);
        assertThat(githubException).isNotNull();
        assertThat(githubException.getMessage()).doesNotContain("gho_", "ghr_");

        return githubException.failure();
    }

    @Test
    void aRefreshReturnsTheNewTokensWithTheTimeTheyWereIssued() {
        GithubAccessToken token = answering(200, """
                {"access_token":"gho_new","expires_in":28800,"refresh_token":"ghr_new","refresh_token_expires_in":15897600,
                 "scope":"repo","token_type":"bearer"}""").refresh("ghr_old");

        assertThat(token.accessToken()).isEqualTo("gho_new");
        assertThat(token.refreshToken()).isEqualTo("ghr_new");
        assertThat(token.issuedAt()).isEqualTo(NOW);
        assertThat(sent.get().url().getPath()).isEqualTo("/access_token");
    }

    @ParameterizedTest
    @CsvSource({
            "bad_refresh_token, RECONNECT_REQUIRED",
            "bad_verification_code, RECONNECT_REQUIRED",
            "incorrect_client_credentials, INTERNAL",
            "redirect_uri_mismatch, INTERNAL",
            "something_new, UPSTREAM_UNAVAILABLE"})
    void theErrorFieldDecides_evenOnA200(String error, Failure expected) {
        GithubOauthClient client = answering(200, "{\"error\":\"" + error + "\"}");

        assertThat(failureOf(() -> client.refresh("ghr_old"))).isEqualTo(expected);
    }

    @Test
    void anUnreadableOrFailedTokenAnswerIsAnOutage() {
        assertThat(failureOf(() -> answering(502, "<html>gho_leak</html>").refresh("ghr_old")))
                .isEqualTo(Failure.UPSTREAM_UNAVAILABLE);
        assertThat(failureOf(() -> answering(200, "").refresh("ghr_old"))).isEqualTo(Failure.UPSTREAM_UNAVAILABLE);
        assertThat(failureOf(() -> client(_ -> Mono.error(new IOException("reset"))).refresh("ghr_old")))
                .isEqualTo(Failure.UPSTREAM_UNAVAILABLE);
    }

    @Test
    void aTokenThatNeverExpiresIsASetupError() {
        assertThat(failureOf(() -> answering(200, "{\"access_token\":\"gho_x\"}").exchange("code", "verifier", "uri")))
                .isEqualTo(Failure.INTERNAL);
    }

    @Test
    void readsTheLogin() {
        assertThat(answering(200, "{\"login\":\"octocat\",\"id\":1}").login("gho_x")).isEqualTo("octocat");
        assertThat(sent.get().headers().getFirst(HttpHeaders.AUTHORIZATION)).isEqualTo("Bearer gho_x");
    }

    @Test
    void aRefusedTokenMeansReconnect() {
        assertThat(failureOf(() -> answering(401, "{}").login("gho_x"))).isEqualTo(Failure.RECONNECT_REQUIRED);
    }

    @Test
    void aRateLimitIsToldApartFromAnOutage() {
        GithubOauthClient limited = client(_ -> Mono.just(ClientResponse.create(HttpStatusCode.valueOf(403))
                .header("x-ratelimit-remaining", "0").body("{}").build()));

        assertThat(failureOf(() -> limited.login("gho_x"))).isEqualTo(Failure.RATE_LIMITED);
        assertThat(failureOf(() -> answering(500, "{}").login("gho_x"))).isEqualTo(Failure.UPSTREAM_UNAVAILABLE);
    }

    @ParameterizedTest
    @ValueSource(ints = {204, 404, 422})
    void aDeletedOrMissingGrantIsGone(int status) {
        assertThatCode(() -> answering(status, "").deleteGrant("gho_x")).doesNotThrowAnyException();
        assertThat(sent.get().method()).isEqualTo(HttpMethod.DELETE);
        assertThat(sent.get().url().getPath()).isEqualTo("/applications/client-id/grant");
        assertThat(sent.get().headers().getFirst(HttpHeaders.AUTHORIZATION)).startsWith("Basic ");
    }

    @ParameterizedTest
    @ValueSource(ints = {401, 500, 503})
    void anyOtherAnswerToAGrantDeletionIsAFailure(int status) {
        assertThat(failureOf(() -> answering(status, "").deleteGrant("gho_x"))).isEqualTo(Failure.UPSTREAM_UNAVAILABLE);
    }
}
