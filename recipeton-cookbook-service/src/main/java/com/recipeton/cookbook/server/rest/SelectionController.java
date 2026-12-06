package com.recipeton.cookbook.server.rest;

import com.recipeton.cookbook.service.SelectionService;
import com.recipeton.cookbook.service.RezeptweltPreparation;
import com.recipeton.cookbook.service.RecipeEditor;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import javax.validation.Valid;
import javax.validation.constraints.NotNull;
import java.io.IOException;
import java.util.Map;

@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
public class SelectionController {
    private final SelectionService selection;

    @GetMapping("/library")
    public Map<String, Object> library(@RequestParam(defaultValue = "") String query,
            @RequestParam(defaultValue = "library") String view, @RequestParam(required = false) String listId, @RequestParam(defaultValue = "false") boolean warnings,
            @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "24") int size) throws IOException {
        return selection.library(query, view, listId, warnings, page, size);
    }

    @GetMapping("/selection")
    public Map<String, Object> status() throws IOException { return selection.status(); }

    @GetMapping("/selection/recipes/{recipeId}/editor")
    public RecipeEditor.Document editor(@PathVariable String recipeId) throws IOException { return selection.editor(recipeId); }

    @PostMapping("/selection/recipes/{recipeId}/editor/preview")
    public RecipeEditor.Document previewEdit(@PathVariable String recipeId, @RequestBody RecipeEditor.Document request) throws IOException { return selection.previewEdit(recipeId, request); }

    @PutMapping("/selection/recipes/{recipeId}/editor")
    public RecipeEditor.Document saveEdit(@PathVariable String recipeId, @RequestBody RecipeEditor.Document request) throws IOException { return selection.saveEdit(recipeId, request); }

    @PostMapping("/selection/recipes/{recipeId}/editor/reset")
    public RecipeEditor.Document resetEdit(@PathVariable String recipeId, @RequestBody VersionRequest request) throws IOException { return selection.resetEdit(recipeId, request.version); }

    @GetMapping("/selection/recipes/{recipeId}/preparation")
    public RezeptweltPreparation.Result preparation(@PathVariable String recipeId) throws IOException {
        return selection.preparation(recipeId);
    }

    @PutMapping("/selection/recipes/{recipeId}")
    public Map<String, Object> select(@PathVariable String recipeId, @Valid @RequestBody SelectRequest request) throws IOException {
        return selection.select(recipeId, request.selected);
    }

    @PutMapping("/selection/favorites/{recipeId}")
    public Map<String, Object> favorite(@PathVariable String recipeId, @Valid @RequestBody SelectRequest request) throws IOException {
        return selection.favorite(recipeId, request.selected);
    }

    @PutMapping("/selection/week/{recipeId}")
    public Map<String, Object> week(@PathVariable String recipeId, @Valid @RequestBody SelectRequest request) throws IOException {
        return selection.week(recipeId, request.selected);
    }

    @PutMapping("/selection/from-favorites")
    public Map<String, Object> selectFavorites(@Valid @RequestBody FavoritesRequest request) throws IOException {
        return selection.selectFavorites(Boolean.TRUE.equals(request.confirmReplace));
    }

    @PostMapping("/selection/lists")
    public Map<String, Object> createList(@Valid @RequestBody ListRequest request) throws IOException { return selection.createList(request.name); }

    @PutMapping("/selection/lists/{listId}")
    public Map<String, Object> renameList(@PathVariable String listId, @Valid @RequestBody ListRequest request) throws IOException { return selection.renameList(listId, request.name); }

    @DeleteMapping("/selection/lists/{listId}")
    public Map<String, Object> deleteList(@PathVariable String listId) throws IOException { return selection.deleteList(listId); }

    @PutMapping("/selection/lists/{listId}/recipes/{recipeId}")
    public Map<String, Object> listRecipe(@PathVariable String listId, @PathVariable String recipeId, @Valid @RequestBody SelectRequest request) throws IOException {
        return selection.listRecipe(listId, recipeId, request.selected);
    }

    @PutMapping("/selection/from-list/{listId}")
    public Map<String, Object> selectList(@PathVariable String listId, @Valid @RequestBody FavoritesRequest request) throws IOException {
        return selection.selectList(listId, Boolean.TRUE.equals(request.confirmReplace));
    }

    @PutMapping("/selection/review/{recipeId}")
    public Map<String, Object> review(@PathVariable String recipeId, @Valid @RequestBody ReviewRequest request) throws IOException {
        return selection.review(recipeId, Boolean.TRUE.equals(request.confirmManual));
    }

    @PostMapping("/selection/update")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public Map<String, Object> update(@Valid @RequestBody UpdateRequest request) throws IOException {
        return selection.startUpdate(Boolean.TRUE.equals(request.confirmIdle));
    }

    public static class SelectRequest { @NotNull public Boolean selected; }
    public static class VersionRequest { public String version; }
    public static class UpdateRequest { @NotNull public Boolean confirmIdle; }
    public static class FavoritesRequest { @NotNull public Boolean confirmReplace; }
    public static class ReviewRequest { @NotNull public Boolean confirmManual; }
    public static class ListRequest { @NotNull public String name; }

    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<Map<String, String>> invalidRequest(ResponseStatusException error) {
        return ResponseEntity.status(error.getStatus()).body(java.util.Collections.singletonMap("errorMessage", error.getReason()));
    }
}
