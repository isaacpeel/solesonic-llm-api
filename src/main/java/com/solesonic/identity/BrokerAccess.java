package com.solesonic.identity;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Who may have the token broker mint an Atlassian or Google token for a user (agentic identity, Phase 4).
 * <p>
 * Before: the MCP server's service account, holding {@code token-mint-<provider>}, named any user id in the body
 * (a confused deputy). Now the MCP server can exchange the user's own on-behalf-of token for one with audience
 * {@code token-broker}, and the broker checks the user in the body is that token's {@code sub} and that the
 * exchanging client ({@code azp}) is the MCP server's broker client.
 * <p>
 * {@code solesonic.identity.broker}: {@code off} accepts only the service role (as before); {@code observe}
 * accepts either and logs which; {@code enforce} accepts only a delegated token for the same user.
 */
@Component("brokerAccess")
public class BrokerAccess {
    private static final Logger log = LoggerFactory.getLogger(BrokerAccess.class);

    private static final String ROLE_PREFIX = "ROLE_token-mint-";

    private final IdentityMode mode;
    private final Set<String> brokerClients;
    private final String audience;

    public BrokerAccess(@Value("${solesonic.identity.broker:off}") String mode,
                        @Value("${solesonic.identity.broker-clients:solesonic-mcp-token-broker}") Set<String> brokerClients,
                        @Value("${solesonic.identity.broker-audience:token-broker}") String audience) {
        this.mode = IdentityMode.parse(mode);
        this.brokerClients = Set.copyOf(brokerClients);
        this.audience = audience;
        log.info("Agentic identity for the token broker: {}", this.mode);
    }

    /**
     * @param provider {@code jira} or {@code gmail}, as in the {@code token-mint-*} role
     */
    public boolean mayMint(Authentication authentication, UUID subject, String provider) {
        boolean serviceRole = authentication.getAuthorities().stream()
                .map(GrantedAuthority::getAuthority)
                .anyMatch((ROLE_PREFIX + provider)::equals);

        Jwt jwt = authentication.getPrincipal() instanceof Jwt principal ? principal : null;
        boolean delegated = jwt != null
                && brokerClients.contains(jwt.getClaimAsString("azp"))
                && subject.toString().equals(jwt.getSubject())
                && audiences(jwt).contains(audience);

        boolean allowed = switch (mode) {
            case OFF -> serviceRole;
            case OBSERVE -> serviceRole || delegated;
            case ENFORCE -> delegated;
        };

        log.info("identity hop=broker provider={} result={} via={} mode={} actor={} sub={}", provider,
                allowed ? "ok" : "denied", delegated ? "delegated" : serviceRole ? "service-role" : "none", mode,
                jwt == null ? "-" : jwt.getClaimAsString("azp"), subject);

        return allowed;
    }

    private static List<String> audiences(Jwt jwt) {
        List<String> audiences = jwt.getAudience();
        return audiences == null ? List.of() : audiences;
    }
}
