package com.solesonic.api.scheduled;

import com.solesonic.exception.scheduled.ScheduledActionException;
import com.solesonic.model.scheduled.ScheduledActionSummary;
import com.solesonic.model.scheduled.ScheduledActionUpdateRequest;
import com.solesonic.service.scheduled.ScheduledActionService;
import com.solesonic.service.security.ResourceOwnershipService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/** A user's scheduled actions. They are created in chat ({@code ScheduledActionTools}). Another user's path is a {@code 404}. */
@RestController
@RequestMapping("/users/{userId}/scheduled-actions")
public class ScheduledActionController {
    private final ScheduledActionService scheduledActionService;
    private final ResourceOwnershipService resourceOwnershipService;

    public ScheduledActionController(ScheduledActionService scheduledActionService, ResourceOwnershipService resourceOwnershipService) {
        this.scheduledActionService = scheduledActionService;
        this.resourceOwnershipService = resourceOwnershipService;
    }

    @GetMapping
    public List<ScheduledActionSummary> list(@PathVariable UUID userId, HttpServletRequest request) {
        requireCaller(userId, request);

        return scheduledActionService.list(userId);
    }

    @PatchMapping("/{actionId}")
    public ScheduledActionSummary update(@PathVariable UUID userId,
                                         @PathVariable UUID actionId,
                                         @RequestBody ScheduledActionUpdateRequest updateRequest,
                                         Authentication authentication,
                                         HttpServletRequest request) {
        requireCaller(userId, request);

        return scheduledActionService.update(userId, actionId, updateRequest, authentication);
    }

    @DeleteMapping("/{actionId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable UUID userId, @PathVariable UUID actionId, HttpServletRequest request) {
        requireCaller(userId, request);

        scheduledActionService.delete(userId, actionId);
    }

    private void requireCaller(UUID userId, HttpServletRequest request) {
        if (!resourceOwnershipService.isOwner(userId, request)) {
            throw ScheduledActionException.notFound();
        }
    }
}
