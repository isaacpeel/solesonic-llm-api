package com.solesonic.identity;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import org.jspecify.annotations.Nullable;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Reads claims from an access token this application has just been given by Keycloak over TLS (an exchange
 * result), to know when it expires and which agent roles it carries. Not verification: tokens arriving from
 * anyone else go through Spring Security's {@code JwtDecoder}.
 */
public final class AccessTokens {
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private AccessTokens() {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Claims(@Nullable Long exp,
                         @Nullable String sub,
                         @Nullable String azp,
                         @JsonProperty("resource_access") @Nullable Map<String, ClientRoles> resourceAccess) {

        public List<String> clientRoles(String clientId) {
            if (resourceAccess == null) {
                return List.of();
            }

            ClientRoles roles = resourceAccess.get(clientId);
            return roles == null || roles.roles() == null ? List.of() : roles.roles();
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ClientRoles(@Nullable List<String> roles) {
    }

    public static Optional<Claims> claims(@Nullable String token) {
        if (token == null) {
            return Optional.empty();
        }

        String[] parts = token.split("\\.");

        if (parts.length < 2) {
            return Optional.empty();
        }

        try {
            byte[] payload = Base64.getUrlDecoder().decode(parts[1]);
            return Optional.of(JSON.readValue(new String(payload, StandardCharsets.UTF_8), Claims.class));
        } catch (IllegalArgumentException | JacksonException unreadable) {
            return Optional.empty();
        }
    }

    public static Optional<Instant> expiry(@Nullable String token) {
        return claims(token).map(Claims::exp).map(Instant::ofEpochSecond);
    }
}
