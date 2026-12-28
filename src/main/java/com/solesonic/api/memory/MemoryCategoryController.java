package com.solesonic.api.memory;

import com.solesonic.model.memory.MemoryCategoryMove;
import com.solesonic.model.memory.MemoryCategoryRequest;
import com.solesonic.model.memory.MemoryCategorySummary;
import com.solesonic.scope.UserRequestContext;
import com.solesonic.service.memory.MemoryCategoryAdminService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * The categories of every user's memories, for members of the {@code izzy-bot-admin} Keycloak group.
 * <p>
 * The gate is on the class, not each method: a path can say something about the person whose memory it
 * is on, so an ordinary user may not even list them. Paths are kept out of the log for the same reason.
 */
@RestController
@RequestMapping("/memory-categories")
@PreAuthorize("hasAuthority('GROUP_izzy-bot-admin')")
public class MemoryCategoryController {
    private static final Logger log = LoggerFactory.getLogger(MemoryCategoryController.class);

    private final MemoryCategoryAdminService memoryCategoryAdminService;
    private final UserRequestContext userRequestContext;

    public MemoryCategoryController(MemoryCategoryAdminService memoryCategoryAdminService, UserRequestContext userRequestContext) {
        this.memoryCategoryAdminService = memoryCategoryAdminService;
        this.userRequestContext = userRequestContext;
    }

    @GetMapping
    public ResponseEntity<List<MemoryCategorySummary>> list() {
        log.info("Admin {} listing memory categories", userRequestContext.getUserId());

        return ResponseEntity.ok(memoryCategoryAdminService.list());
    }

    @PostMapping
    public ResponseEntity<MemoryCategorySummary> add(@RequestBody MemoryCategoryRequest request) {
        MemoryCategorySummary added = memoryCategoryAdminService.add(request.path());

        log.info("Admin {} added a memory category, 0 memories changed", userRequestContext.getUserId());

        return ResponseEntity.status(HttpStatus.CREATED).body(added);
    }

    @PostMapping("/rename")
    public ResponseEntity<Void> rename(@RequestBody MemoryCategoryMove move) {
        int changed = memoryCategoryAdminService.rename(move.from(), move.to());

        log.info("Admin {} renamed a memory category, {} memories changed", userRequestContext.getUserId(), changed);

        return ResponseEntity.noContent().build();
    }

    @PostMapping("/merge")
    public ResponseEntity<Void> merge(@RequestBody MemoryCategoryMove move) {
        int changed = memoryCategoryAdminService.merge(move.from(), move.to());

        log.info("Admin {} merged a memory category, {} memories changed", userRequestContext.getUserId(), changed);

        return ResponseEntity.noContent().build();
    }
}
