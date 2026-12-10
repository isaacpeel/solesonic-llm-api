package com.solesonic.api.command;

import com.solesonic.model.prompt.SlashCommandCatalogResponse;
import com.solesonic.model.prompt.SlashCommand;
import com.solesonic.scope.UserRequestContext;
import com.solesonic.service.flags.FlaggedCommands;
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
    private final FlaggedCommands flaggedCommands;
    private final UserRequestContext userRequestContext;

    public SlashCommandController(SlashCommandService slashCommandService,
                                  FlaggedCommands flaggedCommands,
                                  UserRequestContext userRequestContext) {
        this.slashCommandService = slashCommandService;
        this.flaggedCommands = flaggedCommands;
        this.userRequestContext = userRequestContext;
    }

    /**
     * The catalog is shared by everyone; commands behind a feature flag that is off for this user are left out.
     */
    @GetMapping("/commands")
    public ResponseEntity<SlashCommandCatalogResponse> slashCommands(@RequestParam(name="command", required = false) String command) {
        List<SlashCommand> slashCommands = flaggedCommands.visibleTo(slashCommandService.typeAhead(command),
                userRequestContext.getUserId());
        SlashCommandCatalogResponse slashCommandCatalogResponse = new SlashCommandCatalogResponse(slashCommands);

        return ResponseEntity.ok(slashCommandCatalogResponse);
    }
}
