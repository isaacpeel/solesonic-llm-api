package com.solesonic.api.identity;

import com.solesonic.model.identity.AgentDelegationResponse;
import com.solesonic.scope.UserRequestContext;
import com.solesonic.service.identity.AgentDelegationService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.UUID;

/**
 * The signed-in user's "Connected agents": which agents may act for them in the background (agentic identity,
 * Phase 5). Always the caller's own grants; there is no user id in the path to get wrong.
 */
@RestController
@RequestMapping("/agent-delegations")
public class AgentDelegationController {

    private final AgentDelegationService agentDelegationService;
    private final UserRequestContext userRequestContext;

    public AgentDelegationController(AgentDelegationService agentDelegationService,
                                     UserRequestContext userRequestContext) {
        this.agentDelegationService = agentDelegationService;
        this.userRequestContext = userRequestContext;
    }

    @GetMapping
    public ResponseEntity<List<AgentDelegationResponse>> list() {
        return ResponseEntity.ok(agentDelegationService.list(userId()));
    }

    @PutMapping("/{agent}")
    public ResponseEntity<AgentDelegationResponse> grant(@PathVariable String agent) {
        requireDelegable(agent);
        return ResponseEntity.ok(agentDelegationService.grant(userId(), agent));
    }

    @DeleteMapping("/{agent}")
    public ResponseEntity<Void> revoke(@PathVariable String agent) {
        requireDelegable(agent);
        agentDelegationService.revoke(userId(), agent);
        return ResponseEntity.noContent().build();
    }

    private void requireDelegable(String agent) {
        if (!agentDelegationService.isDelegable(agent)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "No such agent");
        }
    }

    private UUID userId() {
        UUID userId = userRequestContext.getUserId();

        if (userId == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        }

        return userId;
    }
}
