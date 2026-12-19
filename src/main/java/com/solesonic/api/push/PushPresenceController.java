package com.solesonic.api.push;

import com.solesonic.exception.push.PushException;
import com.solesonic.model.push.PushPresenceResponse;
import com.solesonic.service.push.PushPresenceService;
import com.solesonic.service.security.ResourceOwnershipService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Duration;
import java.util.UUID;

/**
 * A client page reporting that it is showing a chat to the user, which stops pushes about that chat
 * while it does (see {@link PushPresenceService}). The viewer id is the page's own, so two tabs or
 * devices on the same chat come and go independently. Only the caller's own presence can be set, and
 * it only ever holds back the caller's own pushes, so the chat id needs no further check.
 */
@RestController
@RequestMapping("/users/{userId}/push-presence/{chatId}/viewers/{viewerId}")
public class PushPresenceController {
    private static final Duration REDIS_TIMEOUT = Duration.ofSeconds(5);

    private final PushPresenceService pushPresenceService;
    private final ResourceOwnershipService resourceOwnershipService;

    public PushPresenceController(PushPresenceService pushPresenceService,
                                  ResourceOwnershipService resourceOwnershipService) {
        this.pushPresenceService = pushPresenceService;
        this.resourceOwnershipService = resourceOwnershipService;
    }

    @PutMapping
    public PushPresenceResponse view(@PathVariable UUID userId,
                                     @PathVariable UUID chatId,
                                     @PathVariable UUID viewerId,
                                     HttpServletRequest request) {
        requireCaller(userId, request);

        pushPresenceService.view(userId, chatId, viewerId).block(REDIS_TIMEOUT);

        return new PushPresenceResponse(pushPresenceService.heartbeat().toSeconds());
    }

    @DeleteMapping
    public ResponseEntity<Void> leave(@PathVariable UUID userId,
                                      @PathVariable UUID chatId,
                                      @PathVariable UUID viewerId,
                                      HttpServletRequest request) {
        requireCaller(userId, request);

        pushPresenceService.leave(userId, chatId, viewerId).block(REDIS_TIMEOUT);

        return ResponseEntity.noContent().build();
    }

    private void requireCaller(UUID userId, HttpServletRequest request) {
        if (!resourceOwnershipService.isOwner(userId, request)) {
            throw PushException.notFound();
        }
    }
}
