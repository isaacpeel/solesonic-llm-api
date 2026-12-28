package com.solesonic.api.user;

import com.solesonic.model.user.AvatarFramingError;
import com.solesonic.model.user.AvatarFramingRequest;
import com.solesonic.model.user.Passkey;
import com.solesonic.model.user.UserAvatarRequest;
import com.solesonic.model.user.UserPreferences;
import com.solesonic.model.user.UserPreferencesPatch;
import com.solesonic.service.security.ResourceOwnershipService;
import com.solesonic.service.user.AvatarFramingService;
import com.solesonic.service.user.AvatarRejectedException;
import com.solesonic.service.user.KeycloakUserClient;
import com.solesonic.service.user.UserAvatarService;
import com.solesonic.service.user.UserPreferencesService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

import java.net.URI;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/users")
public class UserController {
    private final UserPreferencesService userPreferencesService;
    private final ResourceOwnershipService resourceOwnershipService;
    private final UserAvatarService userAvatarService;
    private final AvatarFramingService avatarFramingService;
    private final KeycloakUserClient keycloakUserClient;

    public UserController(UserPreferencesService userPreferencesService,
                          ResourceOwnershipService resourceOwnershipService,
                          UserAvatarService userAvatarService,
                          AvatarFramingService avatarFramingService,
                          KeycloakUserClient keycloakUserClient) {
        this.userPreferencesService = userPreferencesService;
        this.resourceOwnershipService = resourceOwnershipService;
        this.userAvatarService = userAvatarService;
        this.avatarFramingService = avatarFramingService;
        this.keycloakUserClient = keycloakUserClient;
    }

    @GetMapping("/{userId}/preferences")
    public ResponseEntity<UserPreferences> get(@PathVariable UUID userId, HttpServletRequest request) {
        if (!resourceOwnershipService.isOwner(userId, request)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        }

        UserPreferences userPreferences = userPreferencesService.get(userId);

        return ResponseEntity.ok(userPreferences);
    }

    @PostMapping("/{userId}/preferences")
    public ResponseEntity<UserPreferences> save(@PathVariable UUID userId, @RequestBody UserPreferences userPreferences, HttpServletRequest request) {
        if (!resourceOwnershipService.isOwner(userId, request)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        }

        UserPreferences saved = userPreferencesService.save(userId, userPreferences);

        URI location = ServletUriComponentsBuilder.fromCurrentRequest()
                .path("/{id}")
                .buildAndExpand(saved.getUserId())
                .toUri();

        return ResponseEntity.created(location).body(userPreferences);
    }

    @PutMapping("/{userId}/preferences")
    public ResponseEntity<UserPreferences> update(@PathVariable UUID userId,
                                                  @RequestBody UserPreferences userPreferences,
                                                  HttpServletRequest request) {
        if (!resourceOwnershipService.isOwner(userId, request)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        }

        UserPreferences update = userPreferencesService.update(userId, userPreferences);
        return ResponseEntity.ok(update);
    }

    @PatchMapping("/{userId}/preferences")
    public ResponseEntity<UserPreferences> patch(@PathVariable UUID userId,
                                                 @RequestBody UserPreferencesPatch patch,
                                                 HttpServletRequest request) {
        if (!resourceOwnershipService.isOwner(userId, request)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        }

        return ResponseEntity.ok(userPreferencesService.patch(userId, patch));
    }

    @PutMapping("/{userId}/preferences/{addressId}")
    public ResponseEntity<UserPreferences> linkAddress(@PathVariable UUID userId,
                                                        @PathVariable UUID addressId,
                                                        HttpServletRequest request) {
        if (!resourceOwnershipService.isOwner(userId, request)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        }

        UserPreferences updated = userPreferencesService.linkAddress(userId, addressId);
        return ResponseEntity.ok(updated);
    }

    /**
     * Sets the caller's avatar. The bytes live only in Keycloak's native {@code picture}
     * attribute — the API database stores nothing — so the UI reads it back through userinfo.
     */
    @PutMapping("/{userId}/avatar")
    public ResponseEntity<Void> setAvatar(@PathVariable UUID userId,
                                          @RequestBody UserAvatarRequest avatarRequest,
                                          HttpServletRequest request) {
        if (!resourceOwnershipService.isOwner(userId, request)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        }

        try {
            userAvatarService.setAvatar(userId, avatarRequest == null ? null : avatarRequest.avatar());
        } catch (AvatarRejectedException e) {
            return ResponseEntity.status(e.getStatus()).build();
        }

        return ResponseEntity.noContent().build();
    }

    /**
     * Locates the person in a photo so the client can crop a square around them. Nothing is stored:
     * the client crops and then sets the avatar as usual.
     */
    @PostMapping("/{userId}/avatar/framing")
    public ResponseEntity<?> frameAvatar(@PathVariable UUID userId,
                                         @RequestBody AvatarFramingRequest avatarFramingRequest,
                                         HttpServletRequest request) {
        if (!resourceOwnershipService.isOwner(userId, request)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        }

        try {
            return ResponseEntity.ok(avatarFramingService.frame(userId, avatarFramingRequest == null ? null : avatarFramingRequest.image()));
        } catch (AvatarRejectedException e) {
            return ResponseEntity.status(e.getStatus()).body(new AvatarFramingError(e.getMessage()));
        }
    }

    @DeleteMapping("/{userId}/avatar")
    public ResponseEntity<Void> removeAvatar(@PathVariable UUID userId, HttpServletRequest request) {
        if (!resourceOwnershipService.isOwner(userId, request)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        }

        try {
            userAvatarService.removeAvatar(userId);
        } catch (AvatarRejectedException e) {
            return ResponseEntity.status(e.getStatus()).build();
        }

        return ResponseEntity.noContent().build();
    }

    /**
     * Lists the caller's passkeys. Adding and removing them happens on Keycloak's own pages.
     */
    @GetMapping("/{userId}/passkeys")
    public ResponseEntity<List<Passkey>> passkeys(@PathVariable UUID userId, HttpServletRequest request) {
        if (!resourceOwnershipService.isOwner(userId, request)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        }

        return ResponseEntity.ok(keycloakUserClient.findPasskeys(userId));
    }
}
