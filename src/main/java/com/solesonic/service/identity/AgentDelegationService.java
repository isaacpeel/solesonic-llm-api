package com.solesonic.service.identity;

import com.solesonic.model.identity.AgentDelegation;
import com.solesonic.model.identity.AgentDelegationResponse;
import com.solesonic.repository.identity.AgentDelegationRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Users' standing consent for agents to act for them while they are not signed in (agentic identity, Phase 5).
 * <p>
 * Only agents in {@code solesonic.identity.delegable-agents} can be granted. A grant is what lets an agent's
 * background job reach the user (today: the jobs agent's alerts through {@code POST /agent-updates}); revoking
 * it stops the next delivery. A user Keycloak no longer has, or has disabled, loses every grant.
 */
@Service
public class AgentDelegationService {
    private static final Logger log = LoggerFactory.getLogger(AgentDelegationService.class);

    private final AgentDelegationRepository repository;
    private final Clock clock;
    private final Set<String> delegableAgents;

    public AgentDelegationService(AgentDelegationRepository repository,
                                  Clock clock,
                                  @Value("${solesonic.identity.delegable-agents:jobs}") Set<String> delegableAgents) {
        this.repository = repository;
        this.clock = clock;
        this.delegableAgents = new TreeSet<>(delegableAgents);
    }

    public boolean isDelegable(String agent) {
        return delegableAgents.contains(agent);
    }

    /**
     * Every agent the user could grant, granted or not, in name order.
     */
    @Transactional(readOnly = true)
    public List<AgentDelegationResponse> list(UUID userId) {
        Map<String, AgentDelegation> active = repository.findByUserIdAndRevokedIsNullOrderByAgent(userId).stream()
                .collect(Collectors.toMap(AgentDelegation::getAgent, Function.identity(), (first, _) -> first));

        return delegableAgents.stream()
                .map(agent -> Optional.ofNullable(active.get(agent))
                        .map(grant -> new AgentDelegationResponse(agent, true, grant.getCreated(), grant.getLastUsed()))
                        .orElseGet(() -> new AgentDelegationResponse(agent, false, null, null)))
                .toList();
    }

    @Transactional
    public AgentDelegationResponse grant(UUID userId, String agent) {
        requireDelegable(agent);

        Optional<AgentDelegation> existing = repository.findByUserIdAndAgentAndRevokedIsNull(userId, agent);

        if (existing.isPresent()) {
            return response(existing.get());
        }

        AgentDelegation grant = new AgentDelegation();
        grant.setId(UUID.randomUUID());
        grant.setUserId(userId);
        grant.setAgent(agent);
        grant.setCreated(ZonedDateTime.now(clock));

        try {
            repository.saveAndFlush(grant);
        } catch (DataIntegrityViolationException raced) {
            //Granted twice at once: the other request's row is the grant.
            return repository.findByUserIdAndAgentAndRevokedIsNull(userId, agent).map(this::response).orElseThrow(() -> raced);
        }

        log.info("identity delegation granted user={} agent={}", userId, agent);
        return response(grant);
    }

    @Transactional
    public void revoke(UUID userId, String agent) {
        requireDelegable(agent);

        repository.findByUserIdAndAgentAndRevokedIsNull(userId, agent).ifPresent(grant -> {
            grant.setRevoked(ZonedDateTime.now(clock));
            log.info("identity delegation revoked user={} agent={}", userId, agent);
        });
    }

    @Transactional
    public void revokeAll(UUID userId) {
        int revoked = repository.revokeAll(userId, ZonedDateTime.now(clock));

        if (revoked > 0) {
            log.info("identity delegation revoked all user={} count={}", userId, revoked);
        }
    }

    /**
     * Whether {@code agent} may act for {@code userId} now; records the use when it may.
     */
    @Transactional
    public boolean authorize(UUID userId, String agent) {
        Optional<AgentDelegation> grant = repository.findByUserIdAndAgentAndRevokedIsNull(userId, agent);
        grant.ifPresent(active -> active.setLastUsed(ZonedDateTime.now(clock)));
        return grant.isPresent();
    }

    private void requireDelegable(String agent) {
        if (!isDelegable(agent)) {
            throw new IllegalArgumentException("Agent " + agent + " can't act for you in the background.");
        }
    }

    private AgentDelegationResponse response(AgentDelegation grant) {
        return new AgentDelegationResponse(grant.getAgent(), true, grant.getCreated(), grant.getLastUsed());
    }
}
