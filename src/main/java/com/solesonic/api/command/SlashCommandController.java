package com.solesonic.api.command;

import com.solesonic.identity.AgentIdentityService;
import com.solesonic.model.prompt.AgentSlashCommand;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import com.solesonic.model.prompt.SlashCommandCatalogResponse;
import com.solesonic.model.prompt.SlashCommand;
import com.solesonic.service.prompt.SlashCommandService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/slash")
public class SlashCommandController {
    private final SlashCommandService slashCommandService;
    private final AgentIdentityService agentIdentityService;

    public SlashCommandController(SlashCommandService slashCommandService,
                                  AgentIdentityService agentIdentityService) {
        this.slashCommandService = slashCommandService;
        this.agentIdentityService = agentIdentityService;
    }

    /**
     * The catalog is shared by everyone; agents the user has no access to are left out once agentic identity is
     * enforced.
     */
    @GetMapping("/commands")
    public ResponseEntity<SlashCommandCatalogResponse> slashCommands(@RequestParam(name="command", required = false) String command,
                                                                     @AuthenticationPrincipal Jwt jwt) {
        List<SlashCommand> slashCommands = slashCommandService.typeAhead(command).stream()
                .filter(slashCommand -> !(slashCommand instanceof AgentSlashCommand agent)
                        || agentIdentityService.mayUse(jwt, agent.command()))
                .toList();
        SlashCommandCatalogResponse slashCommandCatalogResponse = new SlashCommandCatalogResponse(slashCommands);

        return ResponseEntity.ok(slashCommandCatalogResponse);
    }
}
