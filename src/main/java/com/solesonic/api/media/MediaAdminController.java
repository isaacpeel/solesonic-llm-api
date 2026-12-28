package com.solesonic.api.media;

import com.solesonic.model.media.MediaOwner;
import com.solesonic.service.media.MediaOwnerService;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * What the admin gallery needs across images, videos and 3D models together.
 */
@RestController
@RequestMapping("/media/admin")
public class MediaAdminController {

    private final MediaOwnerService mediaOwnerService;

    public MediaAdminController(MediaOwnerService mediaOwnerService) {
        this.mediaOwnerService = mediaOwnerService;
    }

    /**
     * Everyone who owns at least one image, video or 3D model, by username.
     */
    @PreAuthorize("hasRole('image-admin')")
    @GetMapping(path = "/owners", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<List<MediaOwner>> owners() {
        return ResponseEntity.ok(mediaOwnerService.owners());
    }
}
