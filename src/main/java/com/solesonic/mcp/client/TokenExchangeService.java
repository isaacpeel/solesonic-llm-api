package com.solesonic.mcp.client;

import com.solesonic.identity.AccessTokens;
import com.solesonic.identity.TokenExchangeResponse;
import org.apache.commons.lang3.StringUtils;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.reactive.function.BodyInserters;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

import static com.solesonic.mcp.client.config.TokenExchangeClientConfig.MCP_TOKEN_EXCHANGE_CLIENT;

/**
 * Keycloak standard token exchange on behalf of the signed-in user: the user's token in, a token for one
 * receiver out (the MCP server, an A2A agent). The user's own token never travels further than this.
 * <p>
 * Results are cached per (subject token, audience, scope) until {@value #EXPIRY_MARGIN_SECONDS} seconds before
 * they expire, so a chat turn that makes many MCP requests, or an agent turn with several messages, costs one
 * round trip to Keycloak instead of one per request. The cache key is a hash of the subject token.
 */
@Service
public class TokenExchangeService {
    private static final Logger log = LoggerFactory.getLogger(TokenExchangeService.class);

    public static final String TOKEN_EXCHANGE_GRANT_TYPE = "urn:ietf:params:oauth:grant-type:token-exchange";
    public static final String GRANT_TYPE = "grant_type";
    public static final String CLIENT_ID = "client_id";
    public static final String CLIENT_SECRET = "client_secret";
    public static final String SUBJECT_TOKEN = "subject_token";
    public static final String SUBJECT_TOKEN_TYPE = "subject_token_type";
    public static final String TOKEN_TYPE_ACCESS_TOKEN = "urn:ietf:params:oauth:token-type:access_token";
    public static final String REQUESTED_TOKEN_TYPE = "requested_token_type";
    public static final String AUDIENCE = "audience";
    public static final String SCOPE = "scope";

    static final long EXPIRY_MARGIN_SECONDS = 30;
    static final int MAX_CACHED = 2000;
    private static final long DEFAULT_LIFETIME_SECONDS = 60;

    private final WebClient tokenExchangeClient;
    private final Clock clock;
    private final Map<String, CachedToken> cache = new ConcurrentHashMap<>();

    @Value("${solesonic.llm.token.exchange.client-id}")
    private String tokenExchangeClientId;

    @Value("${solesonic.llm.token.exchange.client-secret}")
    private String tokenExchangeClientSecret;

    /**
     * An optional scope added to every MCP exchange (agentic identity Phase 4: {@code aud-mcp-token-broker}, so
     * the MCP server's broker client is in the OBO token's audience and may exchange it for the token broker).
     * Blank keeps the exchange exactly as before. Set it only after apply-keycloak.sh has created the scope:
     * Keycloak refuses an unknown scope, and every MCP call would then fail.
     */
    @Value("${solesonic.identity.mcp-exchange-scope:}")
    private String mcpExchangeScope = "";

    public TokenExchangeService(@Qualifier(MCP_TOKEN_EXCHANGE_CLIENT) WebClient tokenExchangeClient, Clock clock) {
        this.tokenExchangeClient = tokenExchangeClient;
        this.clock = clock;
    }

    /**
     * The MCP server's on-behalf-of token, as before: no audience restriction (the MCP server checks none).
     */
    public Mono<String> exchangeToken(String subjectToken) {
        return exchangeToken(subjectToken, null, StringUtils.trimToNull(mcpExchangeScope));
    }

    /**
     * A token for {@code audience} (a Keycloak client id) on behalf of the subject token's user.
     *
     * @param audience the receiver's client id, or null for the requesting client's default audiences
     * @param scope    optional client scopes to request (space separated), e.g. {@code aud-agent-news}
     */
    public Mono<String> exchangeToken(String subjectToken, @Nullable String audience, @Nullable String scope) {
        String key = cacheKey(subjectToken, audience, scope);
        CachedToken cached = cache.get(key);

        if (cached != null && cached.expiresAt().minusSeconds(EXPIRY_MARGIN_SECONDS).isAfter(clock.instant())) {
            return Mono.just(cached.token());
        }

        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add(GRANT_TYPE, TOKEN_EXCHANGE_GRANT_TYPE);
        form.add(CLIENT_ID, tokenExchangeClientId);
        form.add(CLIENT_SECRET, tokenExchangeClientSecret);
        form.add(SUBJECT_TOKEN, subjectToken);
        form.add(SUBJECT_TOKEN_TYPE, TOKEN_TYPE_ACCESS_TOKEN);
        form.add(REQUESTED_TOKEN_TYPE, TOKEN_TYPE_ACCESS_TOKEN);

        if (audience != null) {
            form.add(AUDIENCE, audience);
        }

        if (scope != null) {
            form.add(SCOPE, scope);
        }

        return tokenExchangeClient.post()
                .body(BodyInserters.fromFormData(form))
                .retrieve()
                .bodyToMono(TokenExchangeResponse.class)
                .filter(response -> StringUtils.isNotBlank(response.accessToken()))
                .switchIfEmpty(Mono.error(new IllegalStateException("Token exchange returned no access_token")))
                .map(response -> remember(key, response))
                .doOnError(error -> log.info("Token exchange for audience {} failed: {}", audience, error.getMessage()));
    }

    private String remember(String key, TokenExchangeResponse response) {
        Instant expiresAt = AccessTokens.expiry(response.accessToken())
                .orElseGet(() -> clock.instant().plusSeconds(Objects.requireNonNullElse(response.expiresIn(), DEFAULT_LIFETIME_SECONDS)));

        if (cache.size() >= MAX_CACHED) {
            Instant now = clock.instant();
            cache.values().removeIf(entry -> !entry.expiresAt().isAfter(now));

            if (cache.size() >= MAX_CACHED) {
                cache.clear();
            }
        }

        cache.put(key, new CachedToken(response.accessToken(), expiresAt));
        return response.accessToken();
    }

    static String cacheKey(String subjectToken, @Nullable String audience, @Nullable String scope) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            String hash = HexFormat.of().formatHex(digest.digest(subjectToken.getBytes(StandardCharsets.UTF_8)));
            return hash + "|" + Objects.toString(audience, "") + "|" + Objects.toString(scope, "");
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private record CachedToken(String token, Instant expiresAt) {
        @Override
        public String toString() {
            return "CachedToken[token=<redacted>, expiresAt=" + expiresAt + "]";
        }
    }
}
