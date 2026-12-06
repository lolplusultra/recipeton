package com.recipeton.cookbook.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.recipeton.cookbook.config.ApplicationConfiguration;
import com.recipeton.shared.domain.RecipeDefinition;
import com.recipeton.shared.service.RecipeDefinitionStorageService;
import com.recipeton.shared.util.ObjectMapperFactory;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import javax.annotation.PostConstruct;
import javax.annotation.PreDestroy;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.*;
import java.util.stream.Collectors;

/** Server-owned selection; editing never changes the USB device. */
@Service
@Slf4j
@RequiredArgsConstructor
public class SelectionService {
    private final ApplicationConfiguration configuration;
    private final CookbookService cookbooks;
    private final RecipeDefinitionStorageService recipes;
    private final ObjectMapper json = new ObjectMapperFactory().createInstance(false);
    private final ExecutorService executor = Executors.newSingleThreadExecutor(r -> {
        Thread thread = new Thread(r, "selection-builder");
        thread.setDaemon(true);
        return thread;
    });
    @Value("${recipeton.server.security.enabled:true}")
    private boolean securityEnabled;
    private SavedState saved;
    private volatile Process process;
    private Map<String, Entry> catalog = new LinkedHashMap<>();
    private String catalogSignature;
    private RecipeEditStore editStore;

    // '_' is ignored by the TM5 sort-key mapping; '-' sorts before letters/numbers.
    static final String WEEK_PREFIX = "- ";

    public static boolean isManagedBook(String name) {
        return name.matches("Auswahl_[0-9]{8}_[0-9]{6}_[a-f0-9]{8}");
    }

    private Path statePath() { return configuration.getDataRootPath().resolve(".selection.json"); }

    @PostConstruct
    public synchronized void initialize() throws IOException {
        refreshCatalog();
        if (Files.exists(statePath())) {
            saved = json.readValue(statePath().toFile(), SavedState.class);
            boolean migrated = false;
            if (saved.favoriteIds == null) { saved.favoriteIds = new LinkedHashSet<>(); migrated = true; }
            if (saved.reviewedIds == null) { saved.reviewedIds = new LinkedHashSet<>(); migrated = true; }
            if (saved.lists == null) { saved.lists = new ArrayList<>(); migrated = true; }
            if (saved.week == null) { saved.week = new ArrayList<>(); migrated = true; }
            if (saved.publishedWeekIds == null) { saved.publishedWeekIds = new LinkedHashSet<>(); migrated = true; }
            if (saved.publishedRecipeVersions == null) { saved.publishedRecipeVersions = new LinkedHashMap<>(); migrated = true; }
            if (saved.version != 1 || saved.selected == null || saved.job == null ||
                    saved.favoriteIds.stream().anyMatch(id -> !validId(id)) || saved.reviewedIds.stream().anyMatch(id -> !validId(id)) ||
                    saved.selected.stream().anyMatch(r -> r == null || !validId(r.bookId) || !validId(r.recipeId)) ||
                    saved.selected.stream().map(r -> r.recipeId).distinct().count() != saved.selected.size() ||
                    saved.week.stream().anyMatch(r -> r == null || !validId(r.bookId) || !validId(r.recipeId)) ||
                    saved.week.stream().map(r -> r.recipeId).distinct().count() != saved.week.size() ||
                    saved.publishedWeekIds.stream().anyMatch(id -> !validId(id)) ||
                    saved.lists.stream().anyMatch(list -> !validList(list)) ||
                    saved.lists.stream().map(list -> list.id).distinct().count() != saved.lists.size()) {
                throw new IOException("Ungültige .selection.json; Datei sichern und prüfen, nicht automatisch überschreiben.");
            }
            if (migrated) persist();
            if (saved.job.running) {
                saved.job.running = false;
                saved.job.status = "failed";
                saved.job.message = "Der Pi wurde während der Aktualisierung neu gestartet. Auswahl prüfen und erneut starten.";
                persist();
            }
            if ("failed".equals(saved.job.status) && saved.job.id != null &&
                    saved.job.id.equals(cookbooks.getMountedCookbookId()) &&
                    activeSummaries().size() == saved.job.recipeCount && cookbooks.isPublishedCookbookConfirmed(saved.job.id)) {
                saved.job.status = "complete";
                saved.job.message = "Das fertig geprüfte Kochbuch ist nach dem Neustart am USB-Anschluss bereitgestellt.";
                persist();
            }
        } else {
            saved = new SavedState();
            for (CookbookService.RecipeSummary summary : activeSummaries()) {
                Entry entry = catalog.get(summary.getUid());
                if (entry != null) saved.selected.add(new Ref(entry.sourceBookId, entry.id));
            }
            persist();
        }
    }

    private static boolean validId(String value) {
        return value != null && value.matches("[A-Za-z0-9][A-Za-z0-9_-]{0,127}");
    }

    private static boolean validList(RecipeList list) {
        return list != null && validId(list.id) && list.name != null && !list.name.trim().isEmpty() && list.name.length() <= 80 &&
                list.recipes != null && list.recipes.stream().allMatch(ref -> ref != null && validId(ref.bookId) && validId(ref.recipeId)) &&
                list.recipes.stream().map(ref -> ref.recipeId).distinct().count() == list.recipes.size();
    }

    private Path sourceFile(Ref ref, String suffix) throws IOException {
        if (!validId(ref.bookId) || !validId(ref.recipeId)) throw new IOException("Ungültige Rezeptreferenz.");
        Path root = configuration.getDataRootPath().toRealPath();
        Path path = root.resolve(ref.bookId).resolve("recipe").resolve(ref.recipeId + suffix);
        if (!Files.isRegularFile(path) || Files.isSymbolicLink(path) || !path.toRealPath().startsWith(root)) {
            throw new IOException("Quelldatei fehlt oder liegt außerhalb der Bibliothek: " + ref.recipeId);
        }
        return path;
    }

    private synchronized void refreshCatalog() throws IOException {
        List<Path> paths = cookbooks.getLibraryPaths().stream()
                .filter(p -> !isManagedBook(p.getFileName().toString())).collect(Collectors.toList());
        paths.sort(Comparator.comparing(p -> p.getFileName().toString()));
        StringBuilder signature = new StringBuilder(String.valueOf(cookbooks.getMountedCookbookId()));
        for (Path path : paths) signature.append(path).append(Files.getLastModifiedTime(path));
        if (signature.toString().equals(catalogSignature)) return;
        Map<String, Entry> refreshed = new LinkedHashMap<>();
        // Prefer the current source book for IDs present in multiple imports.
        paths.sort(Comparator.comparing(p -> !p.getFileName().toString().equals(cookbooks.getMountedCookbookId())));
        for (Path path : paths) {
            String book = path.getFileName().toString();
            String encoded = Base64.getUrlEncoder().withoutPadding().encodeToString(
                    (Files.getLastModifiedTime(path) + "|" + book).getBytes(StandardCharsets.UTF_8));
            for (CookbookService.RecipeSummary summary : cookbooks.getRecipeSummaries(book)) {
                if (!validId(summary.getUid()) || refreshed.containsKey(summary.getUid())) continue;
                Entry entry = new Entry();
                entry.id = summary.getUid();
                entry.name = summary.getTitle();
                entry.bookId = encoded;
                entry.sourceBookId = book;
                entry.sourceBookName = book.replace('_', ' ');
                entry.keywords = summary.getKeywords() == null ? Collections.emptyList() : summary.getKeywords();
                entry.warning = entry.keywords.contains("Zzz problems");
                refreshed.put(entry.id, entry);
            }
        }
        catalog = refreshed;
        catalogSignature = signature.toString();
    }

    private List<CookbookService.RecipeSummary> activeSummaries() throws IOException {
        String mounted = cookbooks.getMountedCookbookId();
        return mounted == null ? Collections.emptyList() : cookbooks.getRecipeSummaries(mounted);
    }

    private RecipeEditStore edits() {
        if (editStore == null) editStore = new RecipeEditStore(configuration.getDataRootPath());
        return editStore;
    }

    private RecipeDefinition originalRecipe(Ref ref) throws IOException {
        Path path = sourceFile(ref, ".yaml");
        RecipeDefinition definition = recipes.read(path);
        requireEligible(ref, definition);
        if (RezeptweltImportService.BOOK.equals(ref.bookId)) {
            definition = RezeptweltImportService.restoreArchivedStructure(path, definition);
            definition = RezeptweltPreparation.prepare(definition).recipe;
        }
        return definition;
    }

    private Ref editorRef(String id) throws IOException {
        refreshCatalog(); Entry entry = catalog.get(id);
        if (entry == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Originalrezept nicht in der Bibliothek gefunden.");
        return new Ref(entry.sourceBookId, id);
    }

    public synchronized RecipeEditor.Document editor(String id) throws IOException {
        return edits().document(id, originalRecipe(editorRef(id)));
    }
    public synchronized RecipeEditor.Document previewEdit(String id, RecipeEditor.Document input) throws IOException {
        return edits().preview(id, originalRecipe(editorRef(id)), input);
    }
    public synchronized RecipeEditor.Document saveEdit(String id, RecipeEditor.Document input) throws IOException {
        return edits().save(id, originalRecipe(editorRef(id)), input);
    }
    public synchronized RecipeEditor.Document resetEdit(String id, String version) throws IOException {
        return edits().reset(id, originalRecipe(editorRef(id)), version);
    }

    private boolean editedSelectionChanged(Set<String> active) throws IOException {
        Map<String, String> drafts = edits().names();
        for (Ref ref : publicationRefs()) if (active.contains(ref.recipeId)) {
            String previous = Objects.equals(saved.publishedBookId, cookbooks.getMountedCookbookId()) ? saved.publishedRecipeVersions.get(ref.recipeId) : null;
            if (previous != null || drafts.containsKey(ref.recipeId)) {
                try {
                    RecipeDefinition original = originalRecipe(ref);
                    String actual = RecipeEditor.fingerprint(edits().effective(ref.recipeId, original));
                    if (!actual.equals(previous == null ? RecipeEditor.fingerprint(original) : previous)) return true;
                } catch (IOException | ResponseStatusException missing) { return true; }
            }
        }
        return false;
    }

    public synchronized Map<String, Object> status() throws IOException {
        refreshCatalog();
        Set<String> active = activeSummaries().stream().map(CookbookService.RecipeSummary::getUid).collect(Collectors.toSet());
        List<String> selected = saved.selected.stream().map(r -> r.recipeId).collect(Collectors.toList());
        Set<String> week = weekIds();
        List<String> publish = publicationRefs().stream().map(r -> r.recipeId).collect(Collectors.toList());
        Set<String> publishedWeek = Objects.equals(saved.publishedBookId, cookbooks.getMountedCookbookId()) ? saved.publishedWeekIds : Collections.emptySet();
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("selectedIds", selected);
        result.put("weekIds", week);
        result.put("publishIds", publish);
        result.put("favoriteIds", new ArrayList<>(saved.favoriteIds));
        result.put("reviewedIds", new ArrayList<>(saved.reviewedIds));
        result.put("lists", saved.lists.stream().map(RecipeListSummary::new).collect(Collectors.toList()));
        result.put("activeIds", active);
        result.put("libraryCount", catalog.size());
        result.put("libraryImportsWithoutImages", true);
        result.put("sharedRecipeCacheImports", true);
        result.put("dirty", !active.equals(new HashSet<>(publish)) || !week.equals(publishedWeek) || editedSelectionChanged(active));
        String mounted = cookbooks.getMountedCookbookId();
        result.put("activeBookName", mounted == null ? null : isManagedBook(mounted) ? "Meine Rezepte" : mounted.replace('_', ' '));
        result.put("securityEnabled", securityEnabled);
        result.put("buildAvailable", Files.isRegularFile(configuration.getSelectionBuilderScript()));
        Job job = json.convertValue(saved.job, Job.class);
        if (job.running && job.workspace != null) {
            Path progress = Path.of(job.workspace).resolve("progress.json");
            if (Files.isRegularFile(progress)) {
                try { job.message = json.readTree(progress.toFile()).path("message").asText(job.message); }
                catch (IOException ignored) { /* Atomic writer may be between replacement operations. */ }
            }
        }
        job.workspace = null; // Filesystem/log paths are not part of the public API.
        result.put("job", job);
        return result;
    }

    public synchronized Map<String, Object> library(String query, String view, String listId, boolean warnings, int page, int size) throws IOException {
        if (!Arrays.asList("library", "favorites", "week", "selection", "active", "list").contains(view) ||
                (view.equals("list") && findList(listId) == null) || page < 0 || size < 1 || size > 100) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Ungültige Ansicht oder Seitengröße.");
        }
        refreshCatalog();
        Set<String> selected = saved.selected.stream().map(r -> r.recipeId).collect(Collectors.toSet());
        Set<String> week = weekIds();
        Map<String, CookbookService.RecipeSummary> active = new LinkedHashMap<>();
        for (CookbookService.RecipeSummary summary : activeSummaries()) active.put(summary.getUid(), summary);
        Map<String, Entry> candidates = new LinkedHashMap<>(catalog);
        for (Ref ref : publicationRefs()) {
            if (!candidates.containsKey(ref.recipeId)) {
                Entry missing = new Entry();
                missing.id = ref.recipeId;
                missing.name = ref.recipeId + " (Quelle fehlt)";
                missing.sourceBookId = ref.bookId;
                missing.sourceBookName = ref.bookId;
                missing.missing = true;
                candidates.put(missing.id, missing);
            }
        }
        for (String id : saved.favoriteIds) {
            if (!candidates.containsKey(id)) {
                Entry missing = new Entry(); missing.id = id; missing.name = id + " (Quelle fehlt)"; missing.missing = true;
                candidates.put(id, missing);
            }
        }
        RecipeList recipeList = view.equals("list") ? findList(listId) : null;
        if (recipeList != null) {
            for (Ref ref : recipeList.recipes) {
                if (!candidates.containsKey(ref.recipeId)) {
                    Entry missing = new Entry(); missing.id = ref.recipeId; missing.name = ref.recipeId + " (Quelle fehlt)"; missing.missing = true;
                    candidates.put(ref.recipeId, missing);
                }
            }
        }
        if (view.equals("active")) {
            candidates.clear();
            for (CookbookService.RecipeSummary summary : active.values()) {
                Entry entry = catalog.get(summary.getUid());
                entry = entry == null ? new Entry() : json.convertValue(entry, Entry.class);
                entry.id = summary.getUid();
                entry.name = summary.getTitle();
                entry.keywords = summary.getKeywords() == null ? Collections.emptyList() : summary.getKeywords();
                entry.warning = entry.keywords.contains("Zzz problems");
                String mounted = cookbooks.getMountedCookbookId();
                Path path = cookbooks.getCookbookPathsById(mounted).orElseThrow(IOException::new);
                entry.bookId = Base64.getUrlEncoder().withoutPadding().encodeToString(
                        (Files.getLastModifiedTime(path) + "|" + mounted).getBytes(StandardCharsets.UTF_8));
                candidates.put(entry.id, entry);
            }
        }
        Map<String, String> editedNames = edits().names();
        for (String id : editedNames.keySet()) if (candidates.containsKey(id)) {
            Entry copy = json.convertValue(candidates.get(id), Entry.class);
            copy.edited = true;
            if (!view.equals("active")) copy.name = editedNames.get(id);
            candidates.put(id, copy);
        }
        String[] terms = query.trim().toLowerCase(Locale.GERMAN).split("\\s+");
        List<Entry> matches = candidates.values().stream()
                .filter(e -> !view.equals("selection") || selected.contains(e.id))
                .filter(e -> !view.equals("favorites") || saved.favoriteIds.contains(e.id))
                .filter(e -> !view.equals("week") || week.contains(e.id))
                .filter(e -> !view.equals("list") || recipeList.recipes.stream().anyMatch(ref -> ref.recipeId.equals(e.id)))
                .filter(e -> !warnings || e.warning)
                .filter(e -> Arrays.stream(terms).allMatch(t -> (e.name + " " + e.id + " " + String.join(" ", e.keywords))
                        .toLowerCase(Locale.GERMAN).contains(t)))
                .sorted(Comparator.comparing(e -> e.name.toLowerCase(Locale.GERMAN))).collect(Collectors.toList());
        List<Entry> items = new ArrayList<>();
        long offset = (long) page * size;
        for (long i = offset; i < Math.min(offset + size, matches.size()); i++) {
            Entry original = matches.get((int) i);
            if (original.selectable == null || RezeptweltImportService.BOOK.equals(original.sourceBookId)) {
                try {
                    RecipeDefinition definition = recipes.read(sourceFile(new Ref(original.sourceBookId, original.id), ".yaml"));
                    original.reviewRequired = false; // Adding to the selection is the user's review confirmation.
                    original.reviewable = RezeptweltImportService.BOOK.equals(original.sourceBookId) && isManualModelSupported(definition);
                    original.selectable = isEligible(new Ref(original.sourceBookId, original.id), definition);
                    original.unavailableReason = original.selectable ? null : "Nur deutsche TM5-Rezepte sind für diese Auswahl geeignet.";
                    if (original.reviewRequired) original.unavailableReason = original.reviewable ? "Textrezept: vor der TM5-Auswahl öffnen und prüfen." : "Originalmodell nicht für die TM5-Textübernahme freigegeben.";
                } catch (IOException error) {
                    original.selectable = false;
                    original.unavailableReason = "Die Originalquelle ist nicht verfügbar.";
                }
            }
            Entry entry = json.convertValue(original, Entry.class);
            entry.selected = selected.contains(entry.id);
            entry.favorite = saved.favoriteIds.contains(entry.id);
            entry.weekly = week.contains(entry.id);
            entry.onTm5 = active.containsKey(entry.id);
            items.add(entry);
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("items", items);
        result.put("total", matches.size());
        result.put("page", page);
        return result;
    }

    public synchronized Map<String, Object> library(String query, String view, boolean warnings, int page, int size) throws IOException {
        return library(query, view, null, warnings, page, size);
    }

    public synchronized Map<String, Object> select(String id, boolean include) throws IOException {
        refreshCatalog();
        List<Ref> previous = new ArrayList<>(saved.selected);
        if (include) {
            Entry entry = catalog.get(id);
            if (entry == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Rezept nicht in der Bibliothek gefunden.");
            if (saved.selected.stream().noneMatch(r -> r.recipeId.equals(id))) {
                Ref ref = new Ref(entry.sourceBookId, entry.id);
                RecipeDefinition definition = recipes.read(sourceFile(ref, ".yaml"));
                requireEligible(ref, definition);
                sourceFile(ref, ".jpg");
                saved.selected.add(ref);
            }
        } else saved.selected.removeIf(r -> r.recipeId.equals(id));
        try { persist(); } catch (IOException error) { saved.selected = previous; throw error; }
        return status();
    }

    private Set<String> weekIds() {
        return saved.week.stream().map(r -> r.recipeId).collect(Collectors.toCollection(LinkedHashSet::new));
    }

    private List<Ref> publicationRefs() {
        Map<String, Ref> combined = new LinkedHashMap<>();
        for (Ref ref : saved.week) combined.put(ref.recipeId, new Ref(ref.bookId, ref.recipeId));
        for (Ref ref : saved.selected) combined.putIfAbsent(ref.recipeId, new Ref(ref.bookId, ref.recipeId));
        return new ArrayList<>(combined.values());
    }

    public synchronized Map<String, Object> week(String id, boolean include) throws IOException {
        if (!validId(id)) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Ungültige Rezept-ID.");
        refreshCatalog();
        List<Ref> previous = new ArrayList<>(saved.week);
        if (include) {
            Entry entry = catalog.get(id);
            if (entry == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Rezept nicht in der Bibliothek gefunden.");
            if (saved.week.stream().noneMatch(r -> r.recipeId.equals(id))) {
                Ref ref = new Ref(entry.sourceBookId, id);
                requireEligible(ref, recipes.read(sourceFile(ref, ".yaml")));
                sourceFile(ref, ".jpg");
                saved.week.add(ref);
            }
        } else saved.week.removeIf(r -> r.recipeId.equals(id));
        try { persist(); } catch (IOException error) { saved.week = previous; throw error; }
        return status();
    }

    private boolean isManualModelSupported(RecipeDefinition definition) {
        return definition.getDevices() != null && !definition.getDevices().isEmpty() &&
                definition.getDevices().stream().allMatch(d -> d.equals("TM31") || d.equals("TM5"));
    }

    private boolean isEligible(Ref ref, RecipeDefinition definition) {
        return definition.getLocale() != null && definition.getLocale().toLowerCase(Locale.ROOT).startsWith("de") &&
                (RezeptweltImportService.BOOK.equals(ref.bookId) ? isManualModelSupported(definition) :
                        definition.getDevices() != null && definition.getDevices().contains("TM5"));
    }

    private void requireEligible(Ref ref, RecipeDefinition definition) {
        if (!isEligible(ref, definition)) throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                "Nur deutsche TM5-Rezepte bzw. Rezeptwelt-Originale für TM31/TM5 können vorgemerkt werden.");
    }

    public synchronized RezeptweltPreparation.Result preparation(String id) throws IOException {
        refreshCatalog();
        Entry entry = catalog.get(id);
        if (entry == null || !RezeptweltImportService.BOOK.equals(entry.sourceBookId))
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Kein Rezeptwelt-Original gefunden.");
        Ref ref = new Ref(entry.sourceBookId, id);
        Path path = sourceFile(ref, ".yaml");
        RecipeDefinition definition = RezeptweltImportService.restoreArchivedStructure(path, recipes.read(path));
        requireEligible(ref, definition);
        return RezeptweltPreparation.prepare(definition);
    }

    public synchronized Map<String, Object> favorite(String id, boolean include) throws IOException {
        refreshCatalog();
        if (include && !catalog.containsKey(id)) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Rezept nicht in der Bibliothek gefunden.");
        Set<String> previous = new LinkedHashSet<>(saved.favoriteIds);
        if (include) saved.favoriteIds.add(id); else saved.favoriteIds.remove(id);
        try { persist(); } catch (IOException error) { saved.favoriteIds = previous; throw error; }
        return status();
    }

    public synchronized Map<String, Object> selectFavorites(boolean confirmReplace) throws IOException {
        if (!confirmReplace) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Ersetzen der vorgemerkten Auswahl bestätigen.");
        refreshCatalog();
        List<Ref> replacement = new ArrayList<>();
        for (String id : saved.favoriteIds) {
            Entry entry = catalog.get(id);
            if (entry == null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Favoritenquelle fehlt: " + id);
            Ref ref = new Ref(entry.sourceBookId, id);
            requireEligible(ref, recipes.read(sourceFile(ref, ".yaml")));
            sourceFile(ref, ".jpg");
            replacement.add(ref);
        }
        List<Ref> previous = saved.selected;
        saved.selected = replacement;
        try { persist(); } catch (IOException error) { saved.selected = previous; throw error; }
        return status();
    }

    public synchronized Map<String, Object> createList(String name) throws IOException {
        RecipeList list = new RecipeList();
        list.id = "list_" + UUID.randomUUID().toString().replace("-", "");
        list.name = normalizeListName(name);
        saved.lists.add(list);
        try { persist(); } catch (IOException error) { saved.lists.remove(list); throw error; }
        return status();
    }

    public synchronized Map<String, Object> renameList(String id, String name) throws IOException {
        RecipeList list = requireList(id);
        String previous = list.name;
        list.name = normalizeListName(name);
        try { persist(); } catch (IOException error) { list.name = previous; throw error; }
        return status();
    }

    public synchronized Map<String, Object> deleteList(String id) throws IOException {
        RecipeList list = requireList(id);
        int index = saved.lists.indexOf(list);
        saved.lists.remove(index);
        try { persist(); } catch (IOException error) { saved.lists.add(index, list); throw error; }
        return status();
    }

    public synchronized Map<String, Object> listRecipe(String listId, String recipeId, boolean include) throws IOException {
        refreshCatalog();
        RecipeList list = requireList(listId);
        List<Ref> previous = new ArrayList<>(list.recipes);
        if (include) {
            Entry entry = catalog.get(recipeId);
            if (entry == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Rezept nicht in der Bibliothek gefunden.");
            if (list.recipes.stream().noneMatch(ref -> ref.recipeId.equals(recipeId))) list.recipes.add(new Ref(entry.sourceBookId, recipeId));
        } else list.recipes.removeIf(ref -> ref.recipeId.equals(recipeId));
        try { persist(); } catch (IOException error) { list.recipes = previous; throw error; }
        return status();
    }

    public synchronized Map<String, Object> selectList(String listId, boolean confirmReplace) throws IOException {
        if (!confirmReplace) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Ersetzen der vorgemerkten Auswahl bestätigen.");
        RecipeList list = requireList(listId);
        List<Ref> replacement = new ArrayList<>();
        refreshCatalog();
        for (Ref listed : list.recipes) {
            Entry entry = catalog.get(listed.recipeId);
            if (entry == null) continue;
            Ref ref = new Ref(entry.sourceBookId, entry.id);
            RecipeDefinition definition;
            try {
                definition = recipes.read(sourceFile(ref, ".yaml"));
                sourceFile(ref, ".jpg");
            } catch (IOException error) {
                continue;
            }
            if (!isEligible(ref, definition)) continue;
            replacement.add(ref);
        }
        List<Ref> previous = saved.selected;
        saved.selected = replacement;
        try { persist(); } catch (IOException error) { saved.selected = previous; throw error; }
        return status();
    }

    private String normalizeListName(String name) {
        String normalized = name == null ? "" : name.trim().replaceAll("\\s+", " ");
        if (normalized.isEmpty() || normalized.length() > 80) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Listenname muss 1 bis 80 Zeichen lang sein.");
        return normalized;
    }

    private RecipeList findList(String id) {
        if (!validId(id)) return null;
        return saved.lists.stream().filter(list -> list.id.equals(id)).findFirst().orElse(null);
    }

    private RecipeList requireList(String id) {
        RecipeList list = findList(id);
        if (list == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Liste nicht gefunden.");
        return list;
    }

    public synchronized Map<String, Object> review(String id, boolean confirmed) throws IOException {
        if (!confirmed) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Bitte Originalmodell, Mengen und manuelle Einstellungen prüfen und bestätigen.");
        refreshCatalog();
        Entry entry = catalog.get(id);
        if (entry == null || !RezeptweltImportService.BOOK.equals(entry.sourceBookId)) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Kein Rezeptwelt-Textrezept.");
        RecipeDefinition definition = recipes.read(sourceFile(new Ref(entry.sourceBookId, id), ".yaml"));
        if (!isManualModelSupported(definition)) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Nur TM31/TM5-Originale sind für diese manuelle Übernahme vorgesehen.");
        boolean existed = saved.reviewedIds.contains(id);
        saved.reviewedIds.add(id);
        try { persist(); } catch (IOException error) { if (!existed) saved.reviewedIds.remove(id); throw error; }
        return status();
    }

    public synchronized Map<String, Object> startUpdate(boolean confirmIdle) throws IOException {
        if (!confirmIdle) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Bitte bestätigen, dass der TM5 nicht kocht.");
        if (saved.job.running) throw new ResponseStatusException(HttpStatus.CONFLICT, "Eine Aktualisierung läuft bereits.");
        List<Ref> snapshot = publicationRefs();
        Set<String> snapshotWeek = weekIds();
        if (!snapshot.isEmpty() && !Files.isRegularFile(configuration.getSelectionBuilderScript())) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Das Werkzeug für die Image-Erstellung ist nicht eingerichtet.");
        }
        Map<String, RecipeDefinition> snapshotRecipes = new LinkedHashMap<>();
        Map<String, String> snapshotVersions = new LinkedHashMap<>();
        for (Ref ref : snapshot) {
            RecipeDefinition definition = edits().effective(ref.recipeId, originalRecipe(ref));
            snapshotVersions.put(ref.recipeId, RecipeEditor.fingerprint(definition));
            // Only the immutable publication copy receives the priority marker.
            RecipeDefinition publication = json.convertValue(definition, RecipeDefinition.class);
            if (snapshotWeek.contains(ref.recipeId)) publication.setName(WEEK_PREFIX + definition.getName());
            snapshotRecipes.put(ref.recipeId, publication);
        }
        String bookName = "Auswahl_" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss")) + "_" + UUID.randomUUID().toString().substring(0, 8);
        Path workspace = configuration.getDataRootPath().toAbsolutePath().getParent().resolve("selection-jobs").resolve(bookName);
        Files.createDirectories(workspace);
        Job job = new Job();
        job.id = bookName;
        job.running = true;
        job.status = "running";
        job.message = "Auswahl wird vorbereitet …";
        job.workspace = workspace.toString();
        job.recipeCount = snapshot.size();
        Job previous = saved.job;
        saved.job = job;
        try { persist(); } catch (IOException error) { saved.job = previous; throw error; }
        executor.submit(() -> runUpdate(snapshot, snapshotRecipes, snapshotVersions, snapshotWeek, bookName, workspace));
        return status();
    }

    private void runUpdate(List<Ref> snapshot, Map<String, RecipeDefinition> snapshotRecipes, Map<String, String> snapshotVersions, Set<String> snapshotWeek, String bookName, Path workspace) {
        try {
            if (snapshot.isEmpty()) cookbooks.doUnpublish();
            else {
                Path importPath = workspace.resolve(bookName).resolve("import");
                Files.createDirectories(importPath);
                for (Ref ref : snapshot) {
                    // Emit JSON-formatted YAML so the independent audit can
                    // independently check the selected local recipe sources.
                    RecipeDefinition definition = snapshotRecipes.get(ref.recipeId);
                    json.writeValue(importPath.resolve(ref.recipeId + ".yaml").toFile(), definition);
                    Files.copy(sourceFile(ref, ".jpg"), importPath.resolve(ref.recipeId + ".jpg"));
                }
                runBuilder(workspace, bookName);
                Path built = workspace.resolve(bookName);
                if (!Files.isRegularFile(built.resolve(bookName + ".iso"))) throw new IOException("Das geprüfte Image fehlt.");
                Path target = configuration.getDataRootPath().resolve(bookName);
                Files.move(built, target); // New immutable generation, never overwrite a mounted image.
                cookbooks.doPublish(bookName);
            }
            synchronized (this) {
                saved.publishedBookId = snapshot.isEmpty() ? null : bookName;
                saved.publishedRecipeVersions = new LinkedHashMap<>(snapshotVersions);
                saved.publishedWeekIds = new LinkedHashSet<>(snapshotWeek);
                saved.job.running = false;
                saved.job.status = "complete";
                saved.job.message = snapshot.isEmpty() ? "TM5-Auswahl geleert. Die Bibliothek bleibt erhalten." : "Auswahl auf dem TM5 bereitgestellt.";
                persist();
            }
        } catch (Exception error) {
            log.error("Selection update failed. job={}", bookName, error);
            synchronized (this) {
                saved.job.running = false;
                saved.job.status = "failed";
                saved.job.message = "Aktualisierung fehlgeschlagen. Die Auswahl bleibt gespeichert. Die Protokolle liegen im Auftragsordner auf dem Pi.";
                try {
                    Path progress = workspace.resolve("progress.json");
                    if (Files.isRegularFile(progress)) {
                        com.fasterxml.jackson.databind.JsonNode detail = json.readTree(progress.toFile());
                        if (detail.path("status").asText().equals("failed")) saved.job.message = detail.path("message").asText(saved.job.message);
                        else if (detail.path("status").asText().equals("built") && error instanceof CookbookPublishException)
                            saved.job.message = "Das Kochbuch ist fertig und geprüft. Nur die USB-Bereitstellung ist fehlgeschlagen. Nicht erneut konvertieren; USB-Verbindung und Protokolle prüfen.";
                    }
                    persist();
                } catch (IOException persistenceError) { log.error("Cannot save failed selection job", persistenceError); }
            }
        } finally { process = null; }
    }

    protected void runBuilder(Path workspace, String bookName) throws IOException, InterruptedException {
        ProcessBuilder builder = new ProcessBuilder(configuration.getSelectionPython(), configuration.getSelectionBuilderScript().toString(),
                "--workspace", workspace.toString(), "--book-name", bookName, "--data-root", configuration.getDataRootPath().toAbsolutePath().toString());
        builder.redirectErrorStream(true).redirectOutput(workspace.resolve("build.log").toFile());
        process = builder.start();
        if (!process.waitFor(configuration.getSelectionBuildTimeoutSeconds(), TimeUnit.SECONDS)) {
            stopProcess();
            throw new IOException("Zeitlimit für den Kochbuchaufbau überschritten.");
        }
        if (process.exitValue() != 0) throw new IOException("Kochbuchaufbau fehlgeschlagen. build.log und progress.json prüfen.");
    }

    private void persist() throws IOException {
        Path temporary = statePath().resolveSibling(".selection.json.tmp");
        json.writerWithDefaultPrettyPrinter().writeValue(temporary.toFile(), saved);
        try { Files.move(temporary, statePath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING); }
        catch (java.nio.file.AtomicMoveNotSupportedException ignored) { Files.move(temporary, statePath(), StandardCopyOption.REPLACE_EXISTING); }
    }

    private void stopProcess() {
        Process current = process;
        if (current != null && current.isAlive()) {
            current.descendants().forEach(ProcessHandle::destroyForcibly);
            current.destroyForcibly();
        }
    }

    @PreDestroy
    public void shutdown() { stopProcess(); executor.shutdownNow(); }

    @Data @NoArgsConstructor @AllArgsConstructor
    public static class Ref { private String bookId; private String recipeId; }
    public static class SavedState { public int version = 1; public List<Ref> selected = new ArrayList<>(); public List<Ref> week = new ArrayList<>(); public Set<String> favoriteIds = new LinkedHashSet<>(); public Set<String> reviewedIds = new LinkedHashSet<>(); public List<RecipeList> lists = new ArrayList<>(); public Job job = new Job(); public String publishedBookId; public Set<String> publishedWeekIds = new LinkedHashSet<>(); public Map<String, String> publishedRecipeVersions = new LinkedHashMap<>(); }
    public static class RecipeList { public String id; public String name; public List<Ref> recipes = new ArrayList<>(); }
    public static class RecipeListSummary {
        public String id; public String name; public List<String> recipeIds;
        RecipeListSummary(RecipeList list) { id = list.id; name = list.name; recipeIds = list.recipes.stream().map(ref -> ref.recipeId).collect(Collectors.toList()); }
    }
    public static class Job { public String id; public String status = "idle"; public String message = ""; public boolean running; public int recipeCount; public String workspace; }
    public static class Entry {
        public String id; public String name; public String bookId; public String sourceBookId; public String sourceBookName;
        public List<String> keywords = Collections.emptyList();
        public Boolean selectable;
        public String unavailableReason;
        public boolean warning; public boolean selected; public boolean favorite; public boolean weekly; public boolean reviewRequired; public boolean reviewable; public boolean onTm5; public boolean missing; public boolean edited;
    }
}
