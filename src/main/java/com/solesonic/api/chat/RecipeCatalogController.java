package com.solesonic.api.chat;

import com.solesonic.model.chat.RecipeCatalogRequest;
import com.solesonic.service.chat.RecipeCatalogService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** Saves recipe cards to the caller's catalog. The caller comes only from the bearer token. */
@RestController
@RequestMapping("/catalog/recipes")
public class RecipeCatalogController {
    private final RecipeCatalogService recipeCatalogService;

    public RecipeCatalogController(RecipeCatalogService recipeCatalogService) {
        this.recipeCatalogService = recipeCatalogService;
    }

    @GetMapping
    public ResponseEntity<List<String>> cardIds() {
        return ResponseEntity.ok(recipeCatalogService.cardIds());
    }

    @PostMapping
    public ResponseEntity<Void> add(@RequestBody RecipeCatalogRequest recipeCatalogRequest) {
        recipeCatalogService.add(recipeCatalogRequest);

        return ResponseEntity.noContent().build();
    }
}
