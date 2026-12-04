package com.recipeton.cookbook.server.rest;

import com.recipeton.cookbook.service.RezeptweltImportService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import javax.validation.Valid;
import javax.validation.constraints.NotBlank;
import javax.validation.constraints.Size;
import java.io.IOException;
import java.util.Collections;
import java.util.Map;

@RestController
@RequestMapping("/api/import")
@RequiredArgsConstructor
public class RecipeImportController {
    private final RezeptweltImportService imports;

    @PostMapping("/rezeptwelt")
    public Map<String, Object> importRecipe(@Valid @RequestBody ImportRequest request) throws IOException {
        return imports.importRecipe(request.url);
    }

    public static class ImportRequest { @NotBlank @Size(max = 2000) public String url; }

    @ExceptionHandler(IOException.class)
    public ResponseEntity<Map<String, String>> failed(IOException error) {
        return ResponseEntity.status(HttpStatus.BAD_GATEWAY).body(Collections.singletonMap("errorMessage", error.getMessage()));
    }

    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<Map<String, String>> invalid(ResponseStatusException error) {
        return ResponseEntity.status(error.getStatus()).body(Collections.singletonMap("errorMessage", error.getReason()));
    }
}
