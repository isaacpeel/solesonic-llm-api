package com.solesonic.api.model3d;

import com.solesonic.model.model3d.Generated3dModelSummary;
import com.solesonic.model.model3d.Model3dFormat;
import com.solesonic.service.model3d.Generated3dModelService;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.time.Duration;
import java.util.UUID;

/**
 * The printable 3D models a user's chats have asked for. A client polls {@code /3d-models/{id}/metadata} until it says
 * {@code completed} or {@code failed}, then fetches the files. Everything is the caller's own; another user's is a {@code 404}.
 */
@RestController
@RequestMapping("/3d-models")
public class Generated3dModelController {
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
        Model3dFormat model3dFormat = Model3dFormat.of(format)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "The format must be stl, 3mf or step"));

        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(model3dFormat.contentType()))
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment()
                        .filename(modelId + "." + model3dFormat.value()).build().toString())
                .cacheControl(CacheControl.maxAge(Duration.ofDays(365)).cachePrivate().immutable())
                .body(new FileSystemResource(generated3dModelService.content(modelId, model3dFormat)));
    }
}
