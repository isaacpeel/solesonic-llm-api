package com.solesonic.identity;

import com.solesonic.exception.a2a.A2AAgentAccessException;
import com.solesonic.mcp.client.TokenExchangeService;
import com.solesonic.service.llm.UserLlmKeyService;
import org.springframework.beans.factory.annotation.Autowired;
import java.util.UUID;
import org.a2aproject.sdk.client.transport.spi.interceptors.ClientCallContext;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Carries the signed-in user to an A2A agent (agentic identity, flows 2 and 5 of the plan).
 * <p>
 * For every message to an agent the user's token is exchanged at Keycloak for one whose audience is exactly
 * that agent's client, {@code agent-<agent name>} (cached until shortly before it expires), and sent as the
 * {@value #IDENTITY_HEADER} header, which LiteLLM forwards because the agent's {@code extra_headers} names it.
 * The agent verifies it and takes the user from {@code sub}.
 * <p>
 * {@code solesonic.identity.agents}: {@code off} sends nothing (as before); {@code observe} sends the token when
 * it can and only logs failures; {@code enforce} refuses the turn when there is no token or the user lacks the
 * agent's {@value #USE_ROLE} role, and hides agents the user can't use from the slash commands.
 */
@Service
public class AgentIdentityService {
    private static final Logger log = LoggerFactory.getLogger(AgentIdentityService.class);

    public static final String IDENTITY_HEADER = "X-Solesonic-Identity";
    public static final String CLIENT_PREFIX = "agent-";
    public static final String SCOPE_PREFIX = "aud-";
    public static final String USE_ROLE = "use";
    public static final String RESOURCE_ACCESS = "resource_access";
    private static final Duration EXCHANGE_TIMEOUT = Duration.ofSeconds(10);

    /**
     * The call context state key carrying the user's own LiteLLM key, which {@code LiteLlmA2AAuthInterceptor} sends
     * in place of the shared gateway key.
     */
    public static final String USER_LITELLM_KEY = "solesonic.userLiteLlmKey";

    private final TokenExchangeService tokenExchangeService;
    private final IdentityMode mode;
    private final @Nullable UserLlmKeyService userLlmKeyService;
    private final boolean perUserKey;

    @Autowired
    public AgentIdentityService(TokenExchangeService tokenExchangeService,
                                @Value("${solesonic.identity.agents:off}") String mode,
                                UserLlmKeyService userLlmKeyService,
                                @Value("${solesonic.a2a.litellm.per-user-key:false}") boolean perUserKey) {
        this.tokenExchangeService = tokenExchangeService;
        this.mode = IdentityMode.parse(mode);
        this.userLlmKeyService = userLlmKeyService;
        this.perUserKey = perUserKey;
        log.info("Agentic identity for A2A agents: {}; per-user LiteLLM keys for agent calls: {}", this.mode, perUserKey);
    }

    public AgentIdentityService(TokenExchangeService tokenExchangeService, String mode) {
        this.tokenExchangeService = tokenExchangeService;
        this.mode = IdentityMode.parse(mode);
        this.userLlmKeyService = null;
        this.perUserKey = false;
    }

    public IdentityMode mode() {
        return mode;
    }

    public static String clientId(String agentName) {
        return CLIENT_PREFIX + agentName;
    }

    public @Nullable ClientCallContext callContext(@Nullable String userToken, String agentName) {
        return callContext(userToken, agentName, null);
    }

    /**
     * The call context for one message to {@code agentName}, or null for none: the identity header when identity
     * is on, and the user's own LiteLLM key when {@code solesonic.a2a.litellm.per-user-key} is on and the user has
     * one (then the gateway sees, bills and rate-limits the user, and forwards them as {@code X-LiteLLM-User-Id}).
     *
     * @param userId the user the message is for; when null it is read from the token's {@code sub}
     * @throws A2AAgentAccessException in enforce mode, when the user can't be carried to the agent
     */
    public @Nullable ClientCallContext callContext(@Nullable String userToken, String agentName, @Nullable UUID userId) {
        Map<String, String> headers = identityHeaders(userToken, agentName);
        Map<String, Object> state = userKeyState(userToken, userId);

        return headers.isEmpty() && state.isEmpty() ? null : new ClientCallContext(state, headers);
    }

    private Map<String, Object> userKeyState(@Nullable String userToken, @Nullable UUID userId) {
        if (!perUserKey || userLlmKeyService == null) {
            return Map.of();
        }

        UUID owner = userId != null ? userId : AccessTokens.claims(userToken).map(AccessTokens.Claims::sub)
                .flatMap(AgentIdentityService::uuid).orElse(null);

        if (owner == null) {
            return Map.of();
        }

        return userLlmKeyService.findKey(owner)
                .<Map<String, Object>>map(key -> Map.of(USER_LITELLM_KEY, key.value()))
                .orElseGet(() -> {
                    log.info("identity hop=a2a user={} has no LiteLLM key; the shared gateway key is used", owner);
                    return Map.of();
                });
    }

    private static Optional<UUID> uuid(@Nullable String value) {
        try {
            return value == null ? Optional.empty() : Optional.of(UUID.fromString(value));
        } catch (IllegalArgumentException notAUuid) {
            return Optional.empty();
        }
    }

    private Map<String, String> identityHeaders(@Nullable String userToken, String agentName) {
        if (!mode.sends()) {
            return Map.of();
        }

        if (userToken == null) {
            log.info("identity hop=a2a agent={} result=missing mode={}", agentName, mode);
            if (mode.enforces()) {
                throw A2AAgentAccessException.noIdentity(agentName);
            }
            return Map.of();
        }

        String clientId = clientId(agentName);
        String agentToken;

        try {
            agentToken = tokenExchangeService.exchangeToken(userToken, clientId, SCOPE_PREFIX + clientId)
                    .block(EXCHANGE_TIMEOUT);
        } catch (RuntimeException exchangeFailed) {
            log.info("identity hop=a2a agent={} result=exchange-failed mode={} ({})", agentName, mode,
                    exchangeFailed.getClass().getSimpleName());
            if (mode.enforces()) {
                throw A2AAgentAccessException.noIdentity(agentName);
            }
            return Map.of();
        }

        Optional<AccessTokens.Claims> claims = AccessTokens.claims(agentToken);
        boolean mayUse = claims.map(c -> c.clientRoles(clientId).contains(USE_ROLE)).orElse(false);
        log.info("identity hop=a2a agent={} result={} mode={} sub={}", agentName, mayUse ? "ok" : "forbidden", mode,
                claims.map(AccessTokens.Claims::sub).orElse("-"));

        if (!mayUse && mode.enforces()) {
            throw A2AAgentAccessException.noAccess(agentName);
        }

        return Map.of(IDENTITY_HEADER, agentToken);
    }

    /**
     * Whether to show {@code agentName} to this user. Always true unless enforcing; also true when the user's
     * token carries no {@code resource_access} at all (a realm that doesn't map client roles into it), so a
     * mapping gap can't hide every agent: the turn itself is still checked.
     */
    public boolean mayUse(@Nullable Jwt userJwt, String agentName) {
        if (!mode.enforces() || userJwt == null) {
            return true;
        }

        Object resourceAccess = userJwt.getClaim(RESOURCE_ACCESS);

        if (!(resourceAccess instanceof Map<?, ?> clients)) {
            return true;
        }

        return clients.get(clientId(agentName)) instanceof Map<?, ?> client
                && client.get("roles") instanceof List<?> roles
                && roles.contains(USE_ROLE);
    }
}
