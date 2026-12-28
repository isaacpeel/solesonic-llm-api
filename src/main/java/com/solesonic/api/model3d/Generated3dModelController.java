package com.solesonic.api.model3d;

import com.solesonic.model.model3d.Generated3dModelSummary;
import com.solesonic.model.model3d.Generated3dModelUpdateRequest;
import com.solesonic.model.model3d.Model3dFormat;
import com.solesonic.service.model3d.Generated3dModelService;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.data.web.PagedModel;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.nio.file.Path;
import java.time.Duration;
import java.util.UUID;

/**
 * The printable 3D models a user's chats have asked for. A client polls {@code /3d-models/{id}/metadata} until it says
 * {@code completed} or {@code failed}, then fetches the files. Everything is the caller's own; another user's is a {@code 404},
 * except under {@code /admin}, for the {@code image-admin} role.
 */
@RestController
@RequestMapping("/3d-models")
public class Generated3dModelController {
    private static final int DEFAULT_PAGE_SIZE = 20;

    private final Generated3dModelService generated3dModelService;

    public Generated3dModelController(Generated3dModelService generated3dModelService) {
        this.generated3dModelService = generated3dModelService;
    }

    @GetMapping(path = "/{modelId}/metadata", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Generated3dModelSummary> metadata(@PathVariable UUID modelId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(generated3dModelService.metadata(modelId));
    }

    /**
     * One of the finished files. They never change once written, so they are cached long.
     */
    @GetMapping("/{modelId}/content")
    public ResponseEntity<Resource> content(@PathVariable UUID modelId, @RequestParam(defaultValue = "stl") String format) {
        Model3dFormat model3dFormat = requireFormat(format);

        return fileResponse(modelId, model3dFormat, generated3dModelService.content(modelId, model3dFormat));
    }

    /**
     * A PNG still of the caller's own finished model.
     */
    @GetMapping("/{modelId}/thumbnail")
    public ResponseEntity<Resource> thumbnail(@PathVariable UUID modelId) {
        return thumbnailResponse(generated3dModelService.thumbnail(modelId));
    }

    /**
     * The caller's own models, newest first: the gallery listing.
     */
    @GetMapping(produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<PagedModel<Generated3dModelSummary>> list(@PageableDefault(size = DEFAULT_PAGE_SIZE) Pageable pageable) {
        return ResponseEntity.ok(new PagedModel<>(generated3dModelService.list(unsorted(pageable))));
    }

    /**
     * Renames the caller's own model.
     */
    @PatchMapping(path = "/{modelId}", consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Generated3dModelSummary> rename(@PathVariable UUID modelId, @RequestBody Generated3dModelUpdateRequest updateRequest) {
        return ResponseEntity.ok(generated3dModelService.rename(modelId, updateRequest.name()));
    }

    @DeleteMapping("/{modelId}")
    public ResponseEntity<Void> delete(@PathVariable UUID modelId) {
        generated3dModelService.delete(modelId);

        return ResponseEntity.noContent().build();
    }

    /**
     * Every user's models, newest first. {@code userId} or {@code username} narrows it to one user.
     */
    @PreAuthorize("hasRole('image-admin')")
    @GetMapping(path = "/admin", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<PagedModel<Generated3dModelSummary>> listAll(@RequestParam(required = false) UUID userId,
                                                                       @RequestParam(required = false) String username,
                                                                       @PageableDefault(size = DEFAULT_PAGE_SIZE) Pageable pageable) {
        return ResponseEntity.ok(new PagedModel<>(generated3dModelService.listAll(userId, username, unsorted(pageable))));
    }

    /**
     * One of the files of any user's finished model.
     */
    @PreAuthorize("hasRole('image-admin')")
    @GetMapping("/admin/{modelId}/content")
    public ResponseEntity<Resource> contentAny(@PathVariable UUID modelId, @RequestParam(defaultValue = "stl") String format) {
        Model3dFormat model3dFormat = requireFormat(format);

        return fileResponse(modelId, model3dFormat, generated3dModelService.contentAny(modelId, model3dFormat));
    }

    /**
     * A PNG still of any user's finished model.
     */
    @PreAuthorize("hasRole('image-admin')")
    @GetMapping("/admin/{modelId}/thumbnail")
    public ResponseEntity<Resource> thumbnailAny(@PathVariable UUID modelId) {
        return thumbnailResponse(generated3dModelService.thumbnailAny(modelId));
    }

    /**
     * Renames any user's model.
     */
    @PreAuthorize("hasRole('image-admin')")
    @PatchMapping(path = "/admin/{modelId}", consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Generated3dModelSummary> renameAny(@PathVariable UUID modelId, @RequestBody Generated3dModelUpdateRequest updateRequest) {
        return ResponseEntity.ok(generated3dModelService.renameAny(modelId, updateRequest.name()));
    }

    /**
     * Deletes any user's model and its files.
     */
    @PreAuthorize("hasRole('image-admin')")
    @DeleteMapping("/admin/{modelId}")
    public ResponseEntity<Void> deleteAny(@PathVariable UUID modelId) {
        generated3dModelService.deleteAny(modelId);

        return ResponseEntity.noContent().build();
    }

    private static Pageable unsorted(Pageable pageable) {
        return PageRequest.of(pageable.getPageNumber(), pageable.getPageSize());
    }

    private static Model3dFormat requireFormat(String format) {
        return Model3dFormat.of(format)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "The format must be stl, 3mf or step"));
    }

    private static ResponseEntity<Resource> thumbnailResponse(Path thumbnail) {
        return ResponseEntity.ok()
                .contentType(MediaType.IMAGE_PNG)
                .cacheControl(CacheControl.maxAge(Duration.ofDays(1)).cachePrivate())
                .body(new FileSystemResource(thumbnail));
    }

    private static ResponseEntity<Resource> fileResponse(UUID modelId, Model3dFormat model3dFormat, Path file) {
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(model3dFormat.contentType()))
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment()
                        .filename(modelId + "." + model3dFormat.value()).build().toString())
                .cacheControl(CacheControl.maxAge(Duration.ofDays(365)).cachePrivate().immutable())
                .body(new FileSystemResource(file));
    }
}
