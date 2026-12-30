package com.solesonic.api.pipeline;

import com.solesonic.model.pipeline.PipelineRunSummary;
import com.solesonic.scope.UserRequestContext;
import com.solesonic.service.pipeline.PipelineRunProgressService;
import com.solesonic.util.AuthenticationTokens;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/**
 * The deploy runs shown in the caller's own chats. A run is started and first shown through the deploy tools in chat; the
 * client polls it here until it ends.
 */
@RestController
@RequestMapping("/pipeline-runs")
public class PipelineRunController {

    private final PipelineRunProgressService pipelineRunProgressService;
    private final UserRequestContext userRequestContext;

    public PipelineRunController(PipelineRunProgressService pipelineRunProgressService, UserRequestContext userRequestContext) {
        this.pipelineRunProgressService = pipelineRunProgressService;
        this.userRequestContext = userRequestContext;
    }

    @GetMapping("/{pipelineRunId}/metadata")
    public ResponseEntity<PipelineRunSummary> metadata(@PathVariable UUID pipelineRunId, Authentication authentication) {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(pipelineRunProgressService.latest(pipelineRunId, userRequestContext.getUserId(),
                        AuthenticationTokens.token(authentication)));
    }
}
