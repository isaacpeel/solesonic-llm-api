package com.solesonic.service.github;

import com.solesonic.exception.github.GithubException;
import com.solesonic.exception.github.GithubException.Failure;
import com.solesonic.model.github.auth.GithubAccessToken;
import com.solesonic.model.github.auth.GithubConnection;
import com.solesonic.model.github.auth.GithubConnectionStatus;
import com.solesonic.repository.github.GithubConnectionRepository;
import com.solesonic.scope.UserRequestContext;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.ArgumentCaptor;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.data.redis.core.ReactiveValueOperations;
import org.springframework.util.MultiValueMap;
import org.springframework.web.util.UriComponentsBuilder;
import reactor.core.publisher.Mono;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class GithubAuthServiceTest {

    private static final UUID USER = UUID.randomUUID();
    private static final String CALLBACK = "https://app.test/github/auth/callback";
    private static final GithubAccessToken TOKEN =
            new GithubAccessToken("gho_a", "ghr_a", 28800, 15897600, "repo", Instant.EPOCH, null);

    private final Map<String, String> redis = new HashMap<>();
    private final UserRequestContext userRequestContext = new UserRequestContext();
    private final GithubOauthClient oauthClient = mock(GithubOauthClient.class);
    private final GithubTokenService tokenService = mock(GithubTokenService.class);
    private final GithubConnectionRepository repository = mock(GithubConnectionRepository.class);
    private GithubAuthService githubAuthService;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        ReactiveStringRedisTemplate redisTemplate = mock(ReactiveStringRedisTemplate.class);
        ReactiveValueOperations<String, String> values = mock(ReactiveValueOperations.class);
        when(redisTemplate.opsForValue()).thenReturn(values);
        when(values.set(anyString(), anyString(), eq(Duration.ofMinutes(10)))).thenAnswer(invocation -> {
            redis.put(invocation.getArgument(0), invocation.getArgument(1));
            return Mono.just(true);
        });
        when(values.getAndDelete(anyString()))
                .thenAnswer(invocation -> Mono.justOrEmpty(redis.remove(invocation.<String>getArgument(0))));

        userRequestContext.setUserId(USER);
        githubAuthService = new GithubAuthService(userRequestContext,
                new GithubOauthStateStore(redisTemplate, JsonMapper.builder().build()), oauthClient, tokenService,
                repository, "https://github.com/login/oauth", "client-id", CALLBACK);
    }

    private MultiValueMap<String, String> startConsent() {
        String uri = githubAuthService.authUri();
        assertThat(uri).startsWith("https://github.com/login/oauth/authorize?");

        return UriComponentsBuilder.fromUriString(uri).build().getQueryParams();
    }

    private static Failure failureOf(ThrowingCallable call) {
        return catchThrowableOfType(GithubException.class, call).failure();
    }

    private void refusesTheState(String state) {
        assertThat(failureOf(() -> githubAuthService.callback("code", state))).isEqualTo(Failure.RECONNECT_REQUIRED);
    }

    @Test
    void theConsentLinkAsksForTheRepoScopeOnlyWithAnS256Challenge() {
        MultiValueMap<String, String> query = startConsent();

        assertThat(query.getFirst("scope")).isEqualTo("repo");
        assertThat(query.getFirst("redirect_uri")).isEqualTo(CALLBACK);
        assertThat(query.getFirst("code_challenge_method")).isEqualTo("S256");
        assertThat(query.getFirst("state")).hasSize(43).isNotEqualTo(startConsent().getFirst("state"));
    }

    @Test
    void theChallengeMatchesTheRfc7636Example() {
        assertThat(GithubAuthService.challenge("dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"))
                .isEqualTo("E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM");
    }

    @Test
    void theCallbackExchangesTheCodeWithTheVerifierOfItsOwnChallengeAndStoresTheConnection() {
        MultiValueMap<String, String> query = startConsent();
        when(oauthClient.exchange(eq("code"), anyString(), eq(CALLBACK))).thenReturn(TOKEN);
        when(oauthClient.login("gho_a")).thenReturn("octocat");

        githubAuthService.callback("code", query.getFirst("state"));

        ArgumentCaptor<String> verifier = ArgumentCaptor.captor();
        verify(oauthClient).exchange(eq("code"), verifier.capture(), eq(CALLBACK));
        assertThat(GithubAuthService.challenge(verifier.getValue())).isEqualTo(query.getFirst("code_challenge"));
        verify(repository).save(new GithubConnection(USER, "octocat", TOKEN));
    }

    @Test
    void anUnknownOrExpiredStateIsRefusedWithoutAnExchange() {
        refusesTheState("never-issued");

        String expired = startConsent().getFirst("state");
        redis.clear();
        refusesTheState(expired);

        verifyNoInteractions(oauthClient, repository);
    }

    @Test
    void aStateWorksOnce() {
        String state = startConsent().getFirst("state");
        when(oauthClient.exchange(any(), any(), any())).thenReturn(TOKEN);
        when(oauthClient.login("gho_a")).thenReturn("octocat");

        githubAuthService.callback("code", state);
        refusesTheState(state);

        verify(oauthClient).exchange(any(), any(), any());
    }

    @Test
    void anotherUsersStateIsRefusedWithoutAnExchange() {
        String state = startConsent().getFirst("state");
        userRequestContext.setUserId(UUID.randomUUID());

        refusesTheState(state);

        verifyNoInteractions(oauthClient, repository);
    }

    @Test
    void theConnectionIsCheckedAtGithub() {
        when(repository.find(USER)).thenReturn(Optional.empty());
        assertThat(githubAuthService.connection()).isEqualTo(new GithubConnectionStatus(false, null));
        verifyNoInteractions(oauthClient);

        when(repository.find(USER)).thenReturn(Optional.of(new GithubConnection(USER, "old-name", TOKEN)));
        when(tokenService.accessToken(USER)).thenReturn(TOKEN);
        when(oauthClient.login("gho_a")).thenReturn("new-name");
        assertThat(githubAuthService.connection()).isEqualTo(new GithubConnectionStatus(true, "new-name"));
    }

    @Test
    void disconnectingDeletesTheGrantThenTheRow() {
        when(repository.find(USER)).thenReturn(Optional.of(new GithubConnection(USER, "octocat", TOKEN)));
        when(tokenService.accessToken(USER)).thenReturn(TOKEN);

        githubAuthService.revoke();

        verify(oauthClient).deleteGrant("gho_a");
        verify(repository).delete(USER);
    }

    @Test
    void disconnectingWithADeadRefreshTokenStillDeletesTheRow() {
        when(repository.find(USER)).thenReturn(Optional.of(new GithubConnection(USER, "octocat", TOKEN)));
        when(tokenService.accessToken(USER)).thenThrow(new GithubException(Failure.RECONNECT_REQUIRED, "bad_refresh_token"));

        githubAuthService.revoke();

        verify(repository).delete(USER);
    }

    @ParameterizedTest
    @EnumSource(value = Failure.class, names = "RECONNECT_REQUIRED", mode = EnumSource.Mode.EXCLUDE)
    void theConnectionStaysWhenGithubCannotDeleteTheGrant(Failure failure) {
        when(repository.find(USER)).thenReturn(Optional.of(new GithubConnection(USER, "octocat", TOKEN)));
        when(tokenService.accessToken(USER)).thenReturn(TOKEN);
        doThrow(new GithubException(failure, "no")).when(oauthClient).deleteGrant("gho_a");

        assertThat(failureOf(githubAuthService::revoke)).isEqualTo(failure);
        verify(repository, never()).delete(any());
    }

    @Test
    void disconnectingWithoutAConnectionDoesNothing() {
        when(repository.find(USER)).thenReturn(Optional.empty());

        githubAuthService.revoke();

        verifyNoInteractions(oauthClient, tokenService);
    }
}
