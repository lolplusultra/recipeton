package com.recipeton.cookbook.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.recipeton.shared.domain.RecipeDefinition;
import com.recipeton.shared.util.ObjectMapperFactory;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;

/** Local, atomically replaced personal drafts, outside every imported book. */
public final class RecipeEditStore {
    private final Path root;
    private final ObjectMapper json = new ObjectMapperFactory().createInstance(false);
    public RecipeEditStore(Path root) { this.root = root; }
    public static class Draft { public String sourceVersion; public RecipeDefinition recipe; }

    private Path folder(String name) throws IOException {
        Path base = root.toRealPath(); Path result = base.resolve(name);
        if (Files.isSymbolicLink(result)) throw new IOException("Verknüpfter Entwurfsordner nicht erlaubt.");
        Files.createDirectories(result);
        if (!result.toRealPath().startsWith(base)) throw new IOException("Entwurfsordner außerhalb der Bibliothek.");
        return result;
    }
    private Path file(String id) throws IOException {
        if (id == null || !id.matches("[A-Za-z0-9][A-Za-z0-9_-]{0,127}")) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Ungültige Rezept-ID.");
        Path file = folder(".recipe-edits").resolve(id + ".json");
        if (Files.isSymbolicLink(file)) throw new IOException("Verknüpfte Entwurfsdatei nicht erlaubt.");
        return file;
    }
    private Draft read(String id) throws IOException {
        Path path = file(id);
        if (!Files.exists(path)) return null;
        if (!Files.isRegularFile(path) || Files.size(path) > 2_000_000) throw new IOException("Ungültiger Rezeptentwurf.");
        Draft draft = json.readValue(path.toFile(), Draft.class);
        if (draft == null || draft.recipe == null || draft.sourceVersion == null) throw new IOException("Beschädigter Rezeptentwurf; Datei sichern und prüfen.");
        return draft;
    }
    public RecipeDefinition effective(String id, RecipeDefinition original) throws IOException {
        Draft draft = read(id); return draft == null ? original : draft.recipe;
    }
    public RecipeEditor.Document document(String id, RecipeDefinition original) throws IOException {
        Draft draft = read(id); String source = RecipeEditor.fingerprint(original);
        RecipeEditor.Document result = RecipeEditor.describe(draft == null ? original : draft.recipe);
        result.version = source + "." + (draft == null ? "original" : RecipeEditor.fingerprint(draft.recipe));
        result.edited = draft != null; result.sourceChanged = draft != null && !source.equals(draft.sourceVersion);
        if (result.sourceChanged) result.warnings.add("Die Importquelle wurde inzwischen aktualisiert. Deine persönliche Fassung wurde nicht überschrieben.");
        return result;
    }
    public RecipeEditor.Document preview(String id, RecipeDefinition original, RecipeEditor.Document input) throws IOException {
        RecipeEditor.Document current = document(id, original); requireVersion(current, input == null ? null : input.version);
        RecipeEditor.Document result = RecipeEditor.describe(RecipeEditor.compile(current.preview, input));
        result.version = current.version; result.edited = current.edited; result.sourceChanged = current.sourceChanged;
        result.warnings.add("Geänderte Mengen auch mit den Mengenangaben im Zubereitungstext vergleichen. Zubehör und Garergebnis selbst prüfen.");
        if (current.sourceChanged) result.warnings.add("Importquelle wurde aktualisiert; persönliche Fassung bleibt erhalten.");
        return result;
    }
    public RecipeEditor.Document save(String id, RecipeDefinition original, RecipeEditor.Document input) throws IOException {
        RecipeEditor.Document validated = preview(id, original, input);
        Draft draft = new Draft(); draft.sourceVersion = RecipeEditor.fingerprint(original); draft.recipe = validated.preview;
        Path target = file(id); backup(id, target);
        Path temporary = target.resolveSibling(id + "." + UUID.randomUUID() + ".part");
        try {
            Files.write(temporary, json.writeValueAsBytes(draft), StandardOpenOption.CREATE_NEW, StandardOpenOption.SYNC);
            try { Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING); }
            catch (AtomicMoveNotSupportedException unsupported) { Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING); }
        } finally { Files.deleteIfExists(temporary); }
        return document(id, original);
    }
    public RecipeEditor.Document reset(String id, RecipeDefinition original, String version) throws IOException {
        requireVersion(document(id, original), version); Path path = file(id); backup(id, path); Files.deleteIfExists(path);
        return document(id, original);
    }
    private void backup(String id, Path path) throws IOException {
        if (Files.exists(path)) Files.copy(path, folder(".recipe-edit-history").resolve(id + "-" + UUID.randomUUID() + ".json"));
    }
    private void requireVersion(RecipeEditor.Document current, String version) {
        if (version == null || !version.equals(current.version)) throw new ResponseStatusException(HttpStatus.CONFLICT,
                "Rezept oder Originalquelle wurde zwischenzeitlich geändert. Entwurf kopieren und Rezept erneut öffnen.");
    }
    public Map<String, String> names() throws IOException {
        Map<String, String> result = new HashMap<>();
        try (java.util.stream.Stream<Path> paths = Files.list(folder(".recipe-edits"))) {
            for (Path path : (Iterable<Path>) paths::iterator) {
                String name = path.getFileName().toString();
                if (name.matches("[A-Za-z0-9][A-Za-z0-9_-]{0,127}\\.json")) {
                    String id = name.substring(0, name.length() - 5); result.put(id, read(id).recipe.getName());
                }
            }
        }
        return result;
    }
}
