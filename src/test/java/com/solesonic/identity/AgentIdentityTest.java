package com.solesonic.identity;

import com.solesonic.exception.a2a.A2AAgentAccessException;
import com.solesonic.exception.agentupdate.AgentUpdateException;
import com.solesonic.mcp.client.TokenExchangeService;
import com.solesonic.model.agentupdate.AgentUpdateErrorCode;
import com.solesonic.model.agentupdate.AgentUpdateRequest;
import com.solesonic.service.identity.AgentDelegationService;
import org.a2aproject.sdk.client.transport.spi.interceptors.ClientCallContext;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AgentIdentityTest {
    private static final UUID USER = UUID.fromString("11111111-2222-3333-4444-555555555555");
    private static final long EXP = Instant.parse("2026-12-11T18:00:00Z").getEpochSecond();

    /**
     * An unsigned token with the given payload: AccessTokens only reads claims of tokens Keycloak just issued.
     */
    static String token(String payloadJson) {
        Base64.Encoder encoder = Base64.getUrlEncoder().withoutPadding();
        return encoder.encodeToString("{\"alg\":\"ES256\"}".getBytes(StandardCharsets.UTF_8)) + "."
                + encoder.encodeToString(payloadJson.getBytes(StandardCharsets.UTF_8)) + ".sig";
    }

    static String agentToken(String agent, boolean use) {
        String roles = use ? "[\"use\"]" : "[]";
        return token("{\"exp\":" + EXP + ",\"sub\":\"" + USER + "\",\"azp\":\"solesonic-mcp\","
                + "\"resource_access\":{\"agent-" + agent + "\":{\"roles\":" + roles + "}}}");
    }

    // --- AccessTokens ---

    @Test
    void readsExpiryAndClientRoles() {
        String token = agentToken("news", true);

        assertThat(AccessTokens.expiry(token)).contains(Instant.ofEpochSecond(EXP));
        assertThat(AccessTokens.claims(token).orElseThrow().clientRoles("agent-news")).containsExactly("use");
        assertThat(AccessTokens.claims(token).orElseThrow().clientRoles("agent-other")).isEmpty();
        assertThat(AccessTokens.claims("not-a-jwt")).isEmpty();
    }

    // --- AgentIdentityService ---

    @Test
    void offSendsNothingAndNeverExchanges() {
        TokenExchangeService exchange = mock(TokenExchangeService.class);

        assertThat(new AgentIdentityService(exchange, "off").callContext("user-token", "news")).isNull();
        verify(exchange, never()).exchangeToken(anyString(), any(), any());
    }

    @Test
    void sendsAnExchangedTokenForExactlyThatAgent() {
        TokenExchangeService exchange = mock(TokenExchangeService.class);
        String agentToken = agentToken("news", true);
        when(exchange.exchangeToken("user-token", "agent-news", "aud-agent-news")).thenReturn(Mono.just(agentToken));

        ClientCallContext context = new AgentIdentityService(exchange, "enforce").callContext("user-token", "news");

        assertThat(context).isNotNull();
        assertThat(context.getHeaders()).containsExactly(Map.entry("X-Solesonic-Identity", agentToken));
    }

    @Test
    void enforceRefusesAUserWithoutTheUseRole() {
        TokenExchangeService exchange = mock(TokenExchangeService.class);
        when(exchange.exchangeToken(anyString(), eq("agent-logs"), anyString())).thenReturn(Mono.just(agentToken("logs", false)));

        assertThatThrownBy(() -> new AgentIdentityService(exchange, "enforce").callContext("user-token", "logs"))
                .isInstanceOf(A2AAgentAccessException.class)
                .hasMessage("You don't have access to the logs agent.");
    }

    @Test
    void observeStillSendsWhatItHasAndNeverRefuses() {
        TokenExchangeService exchange = mock(TokenExchangeService.class);
        when(exchange.exchangeToken(anyString(), eq("agent-logs"), anyString())).thenReturn(Mono.just(agentToken("logs", false)));
        when(exchange.exchangeToken(anyString(), eq("agent-news"), anyString())).thenReturn(Mono.error(new IllegalStateException("down")));

        AgentIdentityService observe = new AgentIdentityService(exchange, "observe");

        assertThat(observe.callContext("user-token", "logs")).isNotNull();
        assertThat(observe.callContext("user-token", "news")).isNull();
        assertThat(observe.callContext(null, "news")).isNull();
    }

    @Test
    void enforceRefusesWhenKeycloakWontExchangeOrThereIsNoUser() {
        TokenExchangeService exchange = mock(TokenExchangeService.class);
        when(exchange.exchangeToken(anyString(), any(), any())).thenReturn(Mono.error(new IllegalStateException("refused")));
        AgentIdentityService enforce = new AgentIdentityService(exchange, "enforce");

        assertThatThrownBy(() -> enforce.callContext("user-token", "news")).isInstanceOf(A2AAgentAccessException.class);
        assertThatThrownBy(() -> enforce.callContext(null, "news")).isInstanceOf(A2AAgentAccessException.class);
    }

    @Test
    void hidesAgentsOnlyWhenEnforcingAndTheUserTokenMapsClientRoles() {
        Jwt withRoles = jwt(Map.of("resource_access", Map.of("agent-news", Map.of("roles", List.of("use")))));
        Jwt withoutMapping = jwt(Map.of("scope", "openid"));

        AgentIdentityService enforce = new AgentIdentityService(mock(TokenExchangeService.class), "enforce");
        assertThat(enforce.mayUse(withRoles, "news")).isTrue();
        assertThat(enforce.mayUse(withRoles, "logs")).isFalse();
        assertThat(enforce.mayUse(withoutMapping, "logs")).isTrue();
        assertThat(new AgentIdentityService(mock(TokenExchangeService.class), "observe").mayUse(withRoles, "logs")).isTrue();
    }

    // --- per-user LiteLLM keys ---

    @Test
    void carriesTheUsersOwnLiteLlmKeyAndTheInterceptorSendsIt() {
        com.solesonic.service.llm.UserLlmKeyService keys = mock(com.solesonic.service.llm.UserLlmKeyService.class);
        when(keys.findKey(USER)).thenReturn(java.util.Optional.of(new com.solesonic.model.llm.LlmApiKey("sk-user-key")));
        AgentIdentityService service = new AgentIdentityService(mock(TokenExchangeService.class), "off", keys, true);

        ClientCallContext byId = service.callContext(null, "news", USER);
        ClientCallContext bySub = service.callContext(agentToken("news", true), "news", null);

        assertThat(byId).isNotNull();
        assertThat(byId.getState()).containsEntry(AgentIdentityService.USER_LITELLM_KEY, "sk-user-key");
        assertThat(byId.getHeaders()).isEmpty();
        assertThat(bySub).isNotNull();
        assertThat(bySub.getState()).containsEntry(AgentIdentityService.USER_LITELLM_KEY, "sk-user-key");

        com.solesonic.config.a2a.LiteLlmA2AAuthInterceptor interceptor = new com.solesonic.config.a2a.LiteLlmA2AAuthInterceptor("sk-shared");
        Map<String, String> headers = Map.of("Authorization", "Bearer user-token");
        assertThat(interceptor.intercept("SendMessage", null, headers, null, byId).getHeaders())
                .containsEntry("x-litellm-api-key", "Bearer sk-user-key")
                .doesNotContainKey("Authorization");
        assertThat(interceptor.intercept("SendMessage", null, headers, null, null).getHeaders())
                .containsEntry("x-litellm-api-key", "Bearer sk-shared");
    }

    @Test
    void aUserWithoutAKeyUsesTheSharedOne() {
        com.solesonic.service.llm.UserLlmKeyService keys = mock(com.solesonic.service.llm.UserLlmKeyService.class);
        when(keys.findKey(USER)).thenReturn(java.util.Optional.empty());

        assertThat(new AgentIdentityService(mock(TokenExchangeService.class), "off", keys, true).callContext(null, "news", USER)).isNull();
        assertThat(new AgentIdentityService(mock(TokenExchangeService.class), "off", keys, false).callContext(null, "news", USER)).isNull();
    }

    // --- TokenExchangeService ---

    @Test
    void exchangeIsCachedPerAudienceUntilShortlyBeforeExpiry() {
        AtomicInteger calls = new AtomicInteger();
        WebClient client = WebClient.builder().exchangeFunction(request -> {
            calls.incrementAndGet();
            return Mono.just(ClientResponse.create(HttpStatus.OK)
                    .header("Content-Type", "application/json")
                    .body("{\"access_token\":\"" + agentToken("news", true) + "\",\"expires_in\":300}")
                    .build());
        }).build();

        TokenExchangeService early = new TokenExchangeService(client, Clock.fixed(Instant.ofEpochSecond(EXP - 300), ZoneOffset.UTC));

        String first = early.exchangeToken("user-token", "agent-news", "aud-agent-news").block();
        String second = early.exchangeToken("user-token", "agent-news", "aud-agent-news").block();
        early.exchangeToken("user-token", "agent-nba", "aud-agent-nba").block();

        assertThat(first).isEqualTo(second);
        assertThat(calls).hasValue(2);

        TokenExchangeService late = new TokenExchangeService(client, Clock.fixed(Instant.ofEpochSecond(EXP - 10), ZoneOffset.UTC));
        late.exchangeToken("user-token", "agent-news", "aud-agent-news").block();
        late.exchangeToken("user-token", "agent-news", "aud-agent-news").block();
        assertThat(calls).hasValue(4);  //within the 30 s margin: never served from the cache
    }

    // --- BrokerAccess ---

    @Test
    void brokerOffAcceptsOnlyTheServiceRole() {
        BrokerAccess off = new BrokerAccess("off", Set.of("solesonic-mcp-token-broker"), "token-broker");

        assertThat(off.mayMint(serviceAccount("jira"), USER, "jira")).isTrue();
        assertThat(off.mayMint(delegated(USER, "solesonic-mcp-token-broker"), USER, "jira")).isFalse();
    }

    @Test
    void brokerEnforceAcceptsOnlyTheSameUsersDelegatedToken() {
        BrokerAccess enforce = new BrokerAccess("enforce", Set.of("solesonic-mcp-token-broker"), "token-broker");
        UUID someoneElse = UUID.randomUUID();

        assertThat(enforce.mayMint(delegated(USER, "solesonic-mcp-token-broker"), USER, "jira")).isTrue();
        assertThat(enforce.mayMint(delegated(USER, "solesonic-mcp-token-broker"), someoneElse, "jira")).isFalse();
        assertThat(enforce.mayMint(delegated(USER, "some-other-client"), USER, "jira")).isFalse();
        assertThat(enforce.mayMint(serviceAccount("jira"), USER, "jira")).isFalse();
    }

    @Test
    void brokerObserveAcceptsEither() {
        BrokerAccess observe = new BrokerAccess("observe", Set.of("solesonic-mcp-token-broker"), "token-broker");

        assertThat(observe.mayMint(serviceAccount("gmail"), USER, "gmail")).isTrue();
        assertThat(observe.mayMint(delegated(USER, "solesonic-mcp-token-broker"), USER, "gmail")).isTrue();
        assertThat(observe.mayMint(serviceAccount("jira"), USER, "gmail")).isFalse();
    }

    // --- AgentUpdateIdentityGuard ---

    @Test
    void agentUpdatesNeedTheAgentsOwnClientAndAGrantWhenEnforced() {
        AgentDelegationService delegations = mock(AgentDelegationService.class);
        when(delegations.authorize(USER, "jobs")).thenReturn(true);
        AgentUpdateIdentityGuard enforce = new AgentUpdateIdentityGuard(delegations, "enforce");
        AgentUpdateRequest request = new AgentUpdateRequest(USER, "jobs", "t", "m", "key-12345678", null, null, null);

        enforce.check(request, callerJwt("agent-jobs"));

        assertThatThrownBy(() -> enforce.check(request, callerJwt("jobs-agent")))
                .isInstanceOfSatisfying(AgentUpdateException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(AgentUpdateErrorCode.UNKNOWN_AGENT));

        when(delegations.authorize(USER, "jobs")).thenReturn(false);
        assertThatThrownBy(() -> enforce.check(request, callerJwt("agent-jobs")))
                .isInstanceOfSatisfying(AgentUpdateException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(AgentUpdateErrorCode.NOT_DELEGATED));

        new AgentUpdateIdentityGuard(delegations, "observe").check(request, callerJwt("jobs-agent"));  //logs only
    }

    // --- helpers ---

    private static Jwt jwt(Map<String, Object> claims) {
        Jwt.Builder builder = Jwt.withTokenValue("t").header("alg", "ES256").subject(USER.toString());
        claims.forEach(builder::claim);
        return builder.build();
    }

    private static Jwt callerJwt(String azp) {
        return jwt(Map.of("azp", azp));
    }

    private static Authentication serviceAccount(String provider) {
        return new TestingAuthenticationToken("service-account", null, "ROLE_token-mint-" + provider);
    }

    private static Authentication delegated(UUID subject, String azp) {
        Jwt jwt = Jwt.withTokenValue("t").header("alg", "ES256").subject(subject.toString())
                .claim("azp", azp).audience(List.of("token-broker", "account")).build();
        return new JwtAuthenticationToken(jwt, List.of(new SimpleGrantedAuthority("ROLE_offline_access")));
    }
}
