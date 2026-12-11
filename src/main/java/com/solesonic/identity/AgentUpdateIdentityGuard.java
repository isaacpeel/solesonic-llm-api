package com.solesonic.identity;

import com.solesonic.exception.agentupdate.AgentUpdateException;
import com.solesonic.model.agentupdate.AgentUpdateRequest;
import com.solesonic.service.identity.AgentDelegationService;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Component;

/**
 * Agentic identity for {@code POST /agent-updates} (Phase 5). Before, any client holding {@code agent-notifier}
 * could name any agent and any user in the body. Now:
 * <ul>
 *     <li>the calling Keycloak client ({@code azp}) must be the named agent's own, {@code agent-<agent>};</li>
 *     <li>the user must have let that agent act for them (an active {@code agent_delegation} grant, given on the
 *     "Connected agents" page).</li>
 * </ul>
 * {@code solesonic.identity.agent-updates}: {@code off} checks nothing (as before); {@code observe} logs the
 * outcome; {@code enforce} refuses a delivery that fails either check (403).
 */
@Component
public class AgentUpdateIdentityGuard {
    private static final Logger log = LoggerFactory.getLogger(AgentUpdateIdentityGuard.class);

    private final AgentDelegationService agentDelegationService;
    private final IdentityMode mode;

    public AgentUpdateIdentityGuard(AgentDelegationService agentDelegationService,
                                    @Value("${solesonic.identity.agent-updates:off}") String mode) {
        this.agentDelegationService = agentDelegationService;
        this.mode = IdentityMode.parse(mode);
        log.info("Agentic identity for agent updates: {}", this.mode);
    }

    public void check(@Nullable AgentUpdateRequest request, @Nullable Jwt caller) {
        if (!mode.sends() || request == null || request.agent() == null || request.userId() == null) {
            return;
        }

        String actor = caller == null ? null : caller.getClaimAsString("azp");
        boolean actorMatches = AgentIdentityService.clientId(request.agent()).equals(actor);
        boolean delegated = agentDelegationService.authorize(request.userId(), request.agent());

        log.info("identity hop=agent-update agent={} actor={} user={} actor_matches={} delegated={} mode={}",
                request.agent(), actor, request.userId(), actorMatches, delegated, mode);

        if (!mode.enforces()) {
            return;
        }

        if (!actorMatches) {
            throw AgentUpdateException.unknownAgent();
        }

        if (!delegated) {
            throw AgentUpdateException.notDelegated();
        }
    }
}
