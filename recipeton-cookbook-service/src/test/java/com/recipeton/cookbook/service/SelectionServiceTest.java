package com.recipeton.cookbook.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.recipeton.cookbook.config.ApplicationConfiguration;
import com.recipeton.shared.service.RecipeDefinitionStorageService;
import com.recipeton.shared.util.ObjectMapperFactory;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.*;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class SelectionServiceTest {
    @TempDir Path root;
    ApplicationConfiguration config;
    CookbookService cookbooks;
    RecipeDefinitionStorageService definitions = new RecipeDefinitionStorageService(new ObjectMapperFactory().createInstance(true));
    ObjectMapper json = new ObjectMapper();
    AtomicReference<String> mounted = new AtomicReference<>("Source");
    FakeSelection selection;
    Path source;

    @BeforeEach void setup() throws Exception {
        config = new ApplicationConfiguration();
        config.setDataRootPath(root.resolve("tmdata"));
        Files.createDirectories(config.getDataRootPath());
        config.setSelectionBuilderScript(Files.writeString(root.resolve("builder.py"), "test fixture"));
        source = Files.createDirectories(config.getDataRootPath().resolve("Source"));
        addRecipe("r1", "Suppe", "de-DE", "TM5");
        addRecipe("r2", "Kuchen", "de-DE", "TM5");
        cookbooks = mock(CookbookService.class);
        when(cookbooks.getLibraryPaths()).thenReturn(Collections.singletonList(source));
        when(cookbooks.getMountedCookbookId()).thenAnswer(i -> mounted.get());
        when(cookbooks.getRecipeSummaries(anyString())).thenAnswer(i -> {
            String book = i.getArgument(0);
            if (book.equals("Source")) return Collections.singletonList(summary("r1", "Suppe"));
            Path path = config.getDataRootPath().resolve(book).resolve(book + ".json");
            return json.readValue(path.toFile(), json.getTypeFactory().constructCollectionType(List.class, CookbookService.RecipeSummary.class));
        });
        when(cookbooks.getCookbookPathsById(anyString())).thenAnswer(i -> Optional.of(config.getDataRootPath().resolve((String) i.getArgument(0))));
        doAnswer(i -> { mounted.set(i.getArgument(0)); return null; }).when(cookbooks).doPublish(anyString());
        doAnswer(i -> { mounted.set(null); return null; }).when(cookbooks).doUnpublish();
        // The catalog may contain more recipes than the initial active image.
        Path library = Files.createDirectories(config.getDataRootPath().resolve("Library"));
        Files.createDirectories(library.resolve("recipe"));
        Files.copy(source.resolve("recipe/r2.yaml"), library.resolve("recipe/r2.yaml"));
        Files.copy(source.resolve("recipe/r2.jpg"), library.resolve("recipe/r2.jpg"));
        json.writeValue(source.resolve("Source.json").toFile(), Collections.singletonList(summary("r1", "Suppe")));
        json.writeValue(library.resolve("Library.json").toFile(), Collections.singletonList(summary("r2", "Kuchen")));
        when(cookbooks.getLibraryPaths()).thenAnswer(i -> new CookbookService(config, new JsonResourceService()).getLibraryPaths());
        doReturn(Collections.singletonList(summary("r2", "Kuchen"))).when(cookbooks).getRecipeSummaries("Library");
        selection = new FakeSelection();
        selection.initialize();
    }

    @AfterEach void stop() { selection.shutdown(); }

    void addRecipe(String id, String name, String locale, String device) throws IOException {
        Path folder = Files.createDirectories(source.resolve("recipe"));
        Files.writeString(folder.resolve(id + ".yaml"), "{\"name\":\"" + name + "\",\"locale\":\"" + locale + "\",\"devices\":[\"" + device + "\"],\"recipeSections\":[{\"ingredients\":[\"1 TL Salz\"],\"instructions\":[\"Salz zugeben.\"]}]}");
        Files.write(folder.resolve(id + ".jpg"), new byte[]{-1, -40, -1, 0});
    }
    CookbookService.RecipeSummary summary(String id, String title) {
        CookbookService.RecipeSummary summary = new CookbookService.RecipeSummary();
        summary.setUid(id); summary.setTitle(title); summary.setKeywords(Collections.emptyList());
        return summary;
    }
    SelectionService.Job job() throws IOException { return (SelectionService.Job) selection.status().get("job"); }

    @Test void migratesActualActiveBookNotTheNamedDemo() throws Exception {
        assertThat(selection.status().get("selectedIds")).isEqualTo(Collections.singletonList("r1"));
        assertThat(selection.status().get("dirty")).isEqualTo(false);
        verify(cookbooks, never()).doPublish(anyString());
    }

    @Test void personalEditsMakeSelectedRecipeDirtyWithoutPublishingOrChangingOriginal() throws Exception {
        Path original = source.resolve("recipe/r1.yaml"); String unchanged = Files.readString(original);
        com.recipeton.cookbook.service.RecipeEditor.Document doc = selection.editor("r1"); doc.name = "Meine Suppe";
        selection.saveEdit("r1", doc);
        assertThat(Files.readString(original)).isEqualTo(unchanged);
        assertThat(selection.status().get("dirty")).isEqualTo(true);
        verify(cookbooks, never()).doPublish(anyString());
        selection.startUpdate(true);
        await().atMost(5, TimeUnit.SECONDS).until(() -> !job().running);
        assertThat(job().status).isEqualTo("complete");
        assertThat(selection.status().get("dirty")).isEqualTo(false);
        Path staged = config.getDataRootPath().resolve(job().id).resolve("import/r1.yaml");
        assertThat(definitions.read(staged).getName()).isEqualTo("Meine Suppe");
        selection.resetEdit("r1", selection.editor("r1").version);
        assertThat(selection.status().get("dirty")).isEqualTo(true);
    }

    @Test void editingRecipeDuringBuildDoesNotChangeThePublishedSnapshot() throws Exception {
        selection.block = true; selection.startUpdate(true);
        assertThat(selection.entered.await(5, TimeUnit.SECONDS)).isTrue();
        RecipeEditor.Document doc = selection.editor("r1"); doc.name = "Nächste Fassung"; selection.saveEdit("r1", doc);
        selection.release.countDown(); await().atMost(5, TimeUnit.SECONDS).until(() -> !job().running);
        assertThat(job().status).isEqualTo("complete");
        assertThat(selection.status().get("dirty")).isEqualTo(true);
        assertThat(definitions.read(config.getDataRootPath().resolve(job().id).resolve("import/r1.yaml")).getName()).isEqualTo("Suppe");
    }

    @Test void recipesWithoutSourceImagesCanBeSelectedAndBuildOnlyOneSelectionImage() throws Exception {
        assertThat(source.resolve("Source.iso")).doesNotExist();
        assertThat(config.getDataRootPath().resolve("Library/Library.iso")).doesNotExist();
        assertThat((List<?>) selection.library("", "library", false, 0, 24).get("items")).hasSize(2);
        assertThat(selection.status().get("libraryImportsWithoutImages")).isEqualTo(true);
        assertThat(selection.status().get("sharedRecipeCacheImports")).isEqualTo(true);
        selection.select("r2", true);
        verify(cookbooks, never()).doPublish(anyString());
        selection.startUpdate(true);
        await().atMost(5, TimeUnit.SECONDS).until(() -> !job().running);
        assertThat(job().status).isEqualTo("complete");
        assertThat(selection.builtIds).containsExactly("r1", "r2");
        assertThat(config.getDataRootPath().resolve(job().id).resolve(job().id + ".iso")).exists();
        assertThat(source.resolve("Source.iso")).doesNotExist();
        assertThat(config.getDataRootPath().resolve("Library/Library.iso")).doesNotExist();
        String publishedId = job().id;
        verify(cookbooks).doPublish(publishedId);
    }

    @Test void addingAndRemovingPersistWithoutPublishingAndSurviveRestart() throws Exception {
        selection.select("r2", true);
        assertThat(selection.status().get("dirty")).isEqualTo(true);
        assertThat(selection.status().get("activeIds")).isEqualTo(Collections.singleton("r1"));
        FakeSelection restored = new FakeSelection();
        try {
            restored.initialize();
            assertThat((List<?>) restored.status().get("selectedIds")).hasSize(2);
            restored.select("r2", false);
            assertThat(restored.status().get("dirty")).isEqualTo(false);
        } finally { restored.shutdown(); }
        verify(cookbooks, never()).doPublish(anyString());
    }

    @Test void duplicateAddIsIdempotentAndSearchIsPaginated() throws Exception {
        selection.select("r2", true); selection.select("r2", true);
        assertThat((List<?>) selection.status().get("selectedIds")).hasSize(2);
        Map<String, Object> result = selection.library("kuchen", "library", false, 0, 1);
        assertThat(result.get("total")).isEqualTo(1);
        assertThat(((SelectionService.Entry) ((List<?>) result.get("items")).get(0)).id).isEqualTo("r2");
        assertThat((List<?>) selection.library("", "library", false, 1, 1).get("items")).hasSize(1);
        assertThatThrownBy(() -> selection.library("", "bad", false, 0, 24)).isInstanceOf(ResponseStatusException.class);
    }

    @Test void requiresIdleConfirmationAndRejectsConcurrentJobs() throws Exception {
        assertThatThrownBy(() -> selection.startUpdate(false)).isInstanceOf(ResponseStatusException.class);
        selection.block = true;
        selection.startUpdate(true);
        assertThat(selection.entered.await(5, TimeUnit.SECONDS)).isTrue();
        assertThatThrownBy(() -> selection.startUpdate(true)).isInstanceOf(ResponseStatusException.class);
        selection.release.countDown();
        await().atMost(5, TimeUnit.SECONDS).until(() -> !job().running);
        assertThat(job().status).isEqualTo("complete");
    }

    @Test void editsDuringBuildDoNotAlterTheSnapshot() throws Exception {
        selection.block = true;
        selection.startUpdate(true);
        assertThat(selection.entered.await(5, TimeUnit.SECONDS)).isTrue();
        selection.select("r2", true);
        selection.release.countDown();
        await().atMost(5, TimeUnit.SECONDS).until(() -> !job().running);
        assertThat(selection.builtIds).containsExactly("r1");
        assertThat(selection.status().get("dirty")).isEqualTo(true);
        assertThat((Set<?>) selection.status().get("activeIds")).hasSize(1);
    }

    @Test void failedBuildNeverPublishesOrDeletesSources() throws Exception {
        selection.fail = true;
        selection.select("r2", true);
        selection.startUpdate(true);
        await().atMost(5, TimeUnit.SECONDS).until(() -> !job().running);
        assertThat(job().status).isEqualTo("failed");
        assertThat(mounted.get()).isEqualTo("Source");
        assertThat(source.resolve("recipe/r1.yaml")).exists();
        verify(cookbooks, never()).doPublish(anyString());
    }

    @Test void emptySelectionDisconnectsOnlyAfterExplicitUpdate() throws Exception {
        selection.select("r1", false);
        verify(cookbooks, never()).doUnpublish();
        selection.startUpdate(true);
        await().atMost(5, TimeUnit.SECONDS).until(() -> !job().running);
        verify(cookbooks).doUnpublish();
        assertThat(selection.status().get("dirty")).isEqualTo(false);
        assertThat(source.resolve("recipe/r1.yaml")).exists();
    }

    @Test void missingSourcesCannotBeAddedAndUnknownIdsAreRejected() throws Exception {
        Files.delete(config.getDataRootPath().resolve("Library/recipe/r2.jpg"));
        assertThatThrownBy(() -> selection.select("r2", true)).isInstanceOf(IOException.class);
        assertThatThrownBy(() -> selection.select("../r1", true)).isInstanceOf(ResponseStatusException.class);
        assertThat((List<?>) selection.status().get("selectedIds")).hasSize(1);
    }

    @Test void unsupportedSourcesRemainVisibleButCannotBeSelected() throws Exception {
        Path file = config.getDataRootPath().resolve("Library/recipe/r2.yaml");
        Files.writeString(file, Files.readString(file).replace("de-DE", "es-ES"));
        Map<String, Object> result = selection.library("Kuchen", "library", false, 0, 24);
        SelectionService.Entry entry = (SelectionService.Entry) ((List<?>) result.get("items")).get(0);
        assertThat(entry.selectable).isFalse();
        assertThat(entry.unavailableReason).contains("deutsche TM5");
        assertThatThrownBy(() -> selection.select("r2", true)).isInstanceOf(ResponseStatusException.class);
        Files.writeString(file, Files.readString(file).replace("es-ES", "de-DE").replace("TM5", "TM6"));
        assertThatThrownBy(() -> selection.select("r2", true)).isInstanceOf(ResponseStatusException.class);
        verify(cookbooks, never()).doPublish(anyString());
    }

    @Test void restartDoesNotResumeAnInterruptedUsbOperation() throws Exception {
        SelectionService.SavedState state = json.readValue(config.getDataRootPath().resolve(".selection.json").toFile(), SelectionService.SavedState.class);
        state.job.running = true;
        json.writeValue(config.getDataRootPath().resolve(".selection.json").toFile(), state);
        FakeSelection restarted = new FakeSelection();
        try {
            restarted.initialize();
            SelectionService.Job job = (SelectionService.Job) restarted.status().get("job");
            assertThat(job.running).isFalse(); assertThat(job.status).isEqualTo("failed");
            verify(cookbooks, never()).doPublish(anyString());
        } finally { restarted.shutdown(); }
    }

    @Test void corruptedStateIsNotSilentlyOverwritten() throws Exception {
        Path path = config.getDataRootPath().resolve(".selection.json");
        Files.writeString(path, "{broken");
        FakeSelection restarted = new FakeSelection();
        try { assertThatThrownBy(restarted::initialize).isInstanceOf(IOException.class); }
        finally { restarted.shutdown(); }
        assertThat(Files.readString(path)).isEqualTo("{broken");
    }

    @Test void favoritesPersistIndependentlyFromDraftAndActiveRecipes() throws Exception {
        selection.favorite("r2", true); selection.favorite("r2", true);
        assertThat((List<?>) selection.status().get("favoriteIds")).isEqualTo(Collections.singletonList("r2"));
        assertThat((List<?>) selection.status().get("selectedIds")).isEqualTo(Collections.singletonList("r1"));
        assertThat(selection.status().get("dirty")).isEqualTo(false);
        assertThat((List<?>) selection.library("", "favorites", false, 0, 24).get("items")).hasSize(1);
        FakeSelection restored = new FakeSelection();
        try { restored.initialize(); assertThat((List<?>) restored.status().get("favoriteIds")).isEqualTo(Collections.singletonList("r2")); }
        finally { restored.shutdown(); }
        selection.favorite("r2", false);
        assertThat((List<?>) selection.status().get("favoriteIds")).isEmpty();
        verify(cookbooks, never()).doPublish(anyString());
    }

    @Test void favoritesReplaceDraftOnlyAfterConfirmationAndNeverPublish() throws Exception {
        selection.favorite("r2", true);
        assertThatThrownBy(() -> selection.selectFavorites(false)).isInstanceOf(ResponseStatusException.class);
        assertThat((List<?>) selection.status().get("selectedIds")).isEqualTo(Collections.singletonList("r1"));
        selection.selectFavorites(true);
        assertThat((List<?>) selection.status().get("selectedIds")).isEqualTo(Collections.singletonList("r2"));
        assertThat(selection.status().get("activeIds")).isEqualTo(Collections.singleton("r1"));
        assertThat(selection.status().get("dirty")).isEqualTo(true);
        verify(cookbooks, never()).doPublish(anyString());
    }

    @Test void customListsPersistAndOnlyReplaceDraftWhenRequested() throws Exception {
        selection.createList("  Abendessen  ");
        List<SelectionService.RecipeListSummary> lists = (List<SelectionService.RecipeListSummary>) selection.status().get("lists");
        String id = lists.get(0).id;
        selection.listRecipe(id, "r2", true);
        assertThat((List<?>) selection.library("", "list", id, false, 0, 24).get("items")).hasSize(1);
        assertThat((List<String>) selection.status().get("selectedIds")).containsExactly("r1");
        FakeSelection restored = new FakeSelection();
        try {
            restored.initialize();
            List<SelectionService.RecipeListSummary> restoredLists = (List<SelectionService.RecipeListSummary>) restored.status().get("lists");
            assertThat(restoredLists.get(0).name).isEqualTo("Abendessen");
            assertThat(restoredLists.get(0).recipeIds).containsExactly("r2");
            restored.renameList(id, "Schnell");
            restored.selectList(id, true);
            assertThat((List<String>) restored.status().get("selectedIds")).containsExactly("r2");
            restored.deleteList(id);
            assertThat((List<?>) restored.status().get("lists")).isEmpty();
        } finally { restored.shutdown(); }
        verify(cookbooks, never()).doPublish(anyString());
    }

    @Test void invalidFavoriteRejectsWholeReplacementWithoutPartialChanges() throws Exception {
        selection.favorite("r1", true); selection.favorite("r2", true);
        Files.delete(config.getDataRootPath().resolve("Library/recipe/r2.jpg"));
        assertThatThrownBy(() -> selection.selectFavorites(true)).isInstanceOf(IOException.class);
        assertThat((List<?>) selection.status().get("selectedIds")).isEqualTo(Collections.singletonList("r1"));
    }

    @Test void legacyStateWithoutFavoriteFieldsMigratesWithoutChangingSelection() throws Exception {
        Path file = config.getDataRootPath().resolve(".selection.json");
        com.fasterxml.jackson.databind.node.ObjectNode old = (com.fasterxml.jackson.databind.node.ObjectNode) json.readTree(file.toFile());
        old.remove("favoriteIds"); old.remove("reviewedIds"); json.writeValue(file.toFile(), old);
        FakeSelection restored = new FakeSelection();
        try {
            restored.initialize();
            assertThat((List<?>) restored.status().get("favoriteIds")).isEmpty();
            assertThat((List<?>) restored.status().get("selectedIds")).isEqualTo(Collections.singletonList("r1"));
        } finally { restored.shutdown(); }
    }

    @Test void addingImportedTm31ConfirmsReviewAndPreparesOnlyTheBuildSnapshot() throws Exception {
        Path book = Files.createDirectories(config.getDataRootPath().resolve(RezeptweltImportService.BOOK));
        Path folder = Files.createDirectories(book.resolve("recipe"));
        String id = "rw_test";
        Files.writeString(folder.resolve(id + ".yaml"), "{\"name\":\"Textrezept\",\"locale\":\"de-DE\",\"devices\":[\"TM31\"],\"recipeSections\":[{\"ingredients\":[\"10 g Salz\"],\"instructions\":[\"10 Sekunden Stufe 4 mischen.\"]}]}");
        Files.write(folder.resolve(id + ".jpg"), new byte[]{-1,-40,-1,0});
        json.writeValue(book.resolve(RezeptweltImportService.BOOK + ".json").toFile(), Collections.singletonList(summary(id, "Textrezept")));
        selection.favorite(id, true);
        SelectionService.Entry entry = (SelectionService.Entry) ((List<?>) selection.library("Textrezept", "library", false, 0, 24).get("items")).get(0);
        assertThat(entry.reviewRequired).isFalse(); assertThat(entry.selectable).isTrue();
        byte[] original = Files.readAllBytes(folder.resolve(id + ".yaml"));
        assertThat(selection.preparation(id).commands).extracting(c -> c.normalized).containsExactly("[10 Sek./Stufe 4]");
        selection.select(id, true);
        selection.selectFavorites(true);
        verify(cookbooks, never()).doPublish(anyString());
        selection.startUpdate(true);
        await().atMost(5, TimeUnit.SECONDS).until(() -> !job().running);
        assertThat(job().status).isEqualTo("complete");
        assertThat(json.readTree(folder.resolve(id + ".yaml").toFile()).path("devices").get(0).asText()).isEqualTo("TM31");
        Path staged = config.getDataRootPath().resolve(job().id + "/import/" + id + ".yaml");
        assertThat(json.readTree(staged.toFile()).path("devices").get(0).asText()).isEqualTo("TM5");
        assertThat(json.readTree(staged.toFile()).path("recipeSections").get(0).path("instructions").get(0).asText()).contains("[10 Sek./Stufe 4]");
        assertThat(Files.readAllBytes(folder.resolve(id + ".yaml"))).isEqualTo(original);
    }

    @Test void completedBuildWithFailedUsbPublishExplainsThatConversionNeedNotBeRepeated() throws Exception {
        doThrow(new CookbookPublishException("Fixture USB failure", new IOException("Fixture")))
                .when(cookbooks).doPublish(anyString());
        selection.startUpdate(true);
        await().atMost(5, TimeUnit.SECONDS).until(() -> !job().running);
        assertThat(job().status).isEqualTo("failed");
        assertThat(job().message).contains("Kochbuch ist fertig und geprüft", "Nicht erneut konvertieren");
    }

    @Test void restartReconcilesRecoveredUsbJobOnlyAfterLiveConfirmationAndPreservesDraft() throws Exception {
        selection.select("r2", true);
        Path file = config.getDataRootPath().resolve(".selection.json");
        saveFailedJobFixture(file);
        when(cookbooks.isPublishedCookbookConfirmed("Source")).thenReturn(false);
        FakeSelection unconfirmed = new FakeSelection();
        try {
            unconfirmed.initialize();
            assertThat(((SelectionService.Job) unconfirmed.status().get("job")).status).isEqualTo("failed");
        } finally { unconfirmed.shutdown(); }
        when(cookbooks.isPublishedCookbookConfirmed("Source")).thenReturn(true);
        FakeSelection restored = new FakeSelection();
        try {
            restored.initialize();
            assertThat(((SelectionService.Job) restored.status().get("job")).status).isEqualTo("complete");
            assertThat((List<?>) restored.status().get("selectedIds")).hasSize(2);
            assertThat(restored.status().get("dirty")).isEqualTo(true);
            verify(cookbooks, never()).doPublish(anyString());
        } finally { restored.shutdown(); }
    }

    @Test void weekPersistsSeparatelyAndCombinesWithoutPublishing() throws Exception {
        selection.week("r2", true); selection.week("r2", true);
        assertThat((Set<String>) selection.status().get("weekIds")).containsExactly("r2");
        assertThat((List<String>) selection.status().get("selectedIds")).containsExactly("r1");
        assertThat((List<?>) selection.status().get("favoriteIds")).isEmpty();
        assertThat((List<String>) selection.status().get("publishIds")).containsExactly("r2", "r1");
        assertThat((List<?>) selection.library("Kuchen", "week", false, 0, 24).get("items")).hasSize(1);
        FakeSelection restored = new FakeSelection();
        try { restored.initialize(); assertThat(restored.status().get("weekIds")).isEqualTo(Collections.singleton("r2")); }
        finally { restored.shutdown(); }
        verify(cookbooks, never()).doPublish(anyString());
    }

    @Test void publicationCombinesWeekAndCurrentOnceAndOnlyMarksPublicationCopy() throws Exception {
        String original = Files.readString(source.resolve("recipe/r1.yaml"));
        selection.select("r2", true);
        selection.week("r1", true);
        selection.startUpdate(true);
        await().atMost(5, TimeUnit.SECONDS).until(() -> !job().running);
        assertThat(job().status).isEqualTo("complete");
        assertThat(job().recipeCount).isEqualTo(2);
        assertThat(selection.builtIds).containsExactly("r1", "r2");
        Path publication = config.getDataRootPath().resolve(job().id).resolve("import");
        assertThat(definitions.read(publication.resolve("r1.yaml")).getName()).isEqualTo("- Suppe");
        assertThat(definitions.read(publication.resolve("r2.yaml")).getName()).isEqualTo("Kuchen");
        assertThat(Files.readString(source.resolve("recipe/r1.yaml"))).isEqualTo(original);
        assertThat(selection.editor("r1").name).isEqualTo("Suppe");
        assertThat(selection.status().get("dirty")).isEqualTo(false);
        assertThat((List<SelectionService.Entry>) selection.library("", "active", false, 0, 24).get("items"))
                .extracting(entry -> entry.name).containsExactly("- Suppe", "Kuchen");
    }

    @Test void sameRecipeIdsStillNeedUpdateWhenWeeklyMarkerChanges() throws Exception {
        selection.week("r1", true);
        assertThat(selection.status().get("dirty")).isEqualTo(true);
        selection.startUpdate(true);
        await().atMost(5, TimeUnit.SECONDS).until(() -> !job().running);
        selection.week("r1", false);
        assertThat((List<String>) selection.status().get("selectedIds")).containsExactly("r1");
        assertThat((List<String>) selection.status().get("publishIds")).containsExactly("r1");
        assertThat(selection.status().get("dirty")).isEqualTo(true);
        selection.startUpdate(true);
        await().atMost(5, TimeUnit.SECONDS).until(() -> !job().running);
        assertThat(definitions.read(config.getDataRootPath().resolve(job().id).resolve("import/r1.yaml")).getName()).isEqualTo("Suppe");
        assertThat(selection.status().get("dirty")).isEqualTo(false);
    }

    @Test void weeklyOnlySelectionIsPublishedAndRequiresTheBuilder() throws Exception {
        selection.select("r1", false); selection.week("r2", true);
        Files.delete(config.getSelectionBuilderScript());
        assertThatThrownBy(() -> selection.startUpdate(true)).isInstanceOf(ResponseStatusException.class);
        Files.writeString(config.getSelectionBuilderScript(), "fixture");
        selection.startUpdate(true);
        await().atMost(5, TimeUnit.SECONDS).until(() -> !job().running);
        assertThat(selection.builtIds).containsExactly("r2");
        verify(cookbooks, never()).doUnpublish();
        assertThat(selection.status().get("dirty")).isEqualTo(false);
    }

    @Test void weeklyChangesDuringBuildDoNotAlterSnapshotOrLosePendingChanges() throws Exception {
        selection.week("r2", true); selection.block = true;
        selection.startUpdate(true);
        assertThat(selection.entered.await(5, TimeUnit.SECONDS)).isTrue();
        selection.week("r2", false); selection.week("r1", true);
        selection.release.countDown();
        await().atMost(5, TimeUnit.SECONDS).until(() -> !job().running);
        Path publication = config.getDataRootPath().resolve(job().id).resolve("import");
        assertThat(definitions.read(publication.resolve("r2.yaml")).getName()).isEqualTo("- Kuchen");
        assertThat(definitions.read(publication.resolve("r1.yaml")).getName()).isEqualTo("Suppe");
        assertThat(selection.status().get("dirty")).isEqualTo(true);
        SelectionService.SavedState persisted = json.readValue(config.getDataRootPath().resolve(".selection.json").toFile(), SelectionService.SavedState.class);
        assertThat(persisted.publishedWeekIds).containsExactly("r2");
        assertThat(persisted.week).extracting(SelectionService.Ref::getRecipeId).containsExactly("r1");
    }

    @Test void weeklyPersonalEditsRemainIndependentOfTheTitleMarker() throws Exception {
        selection.week("r2", true);
        RecipeEditor.Document draft = selection.editor("r2"); draft.name = "Mein Kuchen";
        selection.saveEdit("r2", draft);
        selection.startUpdate(true);
        await().atMost(5, TimeUnit.SECONDS).until(() -> !job().running);
        assertThat(definitions.read(config.getDataRootPath().resolve(job().id).resolve("import/r2.yaml")).getName()).isEqualTo("- Mein Kuchen");
        assertThat(selection.editor("r2").name).isEqualTo("Mein Kuchen");
        assertThat(selection.status().get("dirty")).isEqualTo(false);
        draft = selection.editor("r2"); draft.name = "Neuer Kuchen";
        selection.saveEdit("r2", draft);
        assertThat(selection.status().get("dirty")).isEqualTo(true);
    }

    @Test void missingWeeklySourceCanBeRemovedAndUnsupportedSourceCannotBeAdded() throws Exception {
        selection.week("r2", true);
        Files.delete(config.getDataRootPath().resolve("Library/recipe/r2.jpg"));
        selection.week("r2", false);
        assertThat((Set<?>) selection.status().get("weekIds")).isEmpty();
        assertThatThrownBy(() -> selection.week("r2", true)).isInstanceOf(IOException.class);
        assertThatThrownBy(() -> selection.week("../bad", true)).isInstanceOf(ResponseStatusException.class);
        Path original = source.resolve("recipe/r1.yaml");
        Files.writeString(original, Files.readString(original).replace("TM5", "TM6"));
        assertThatThrownBy(() -> selection.week("r1", true)).isInstanceOf(ResponseStatusException.class);
        verify(cookbooks, never()).doPublish(anyString());
    }

    @Test void legacyWeeklyStateMigratesAndCorruptedWeekIsNotOverwritten() throws Exception {
        Path path = config.getDataRootPath().resolve(".selection.json");
        SelectionService.SavedState state = json.readValue(path.toFile(), SelectionService.SavedState.class);
        state.week = null; state.publishedWeekIds = null; json.writeValue(path.toFile(), state);
        FakeSelection restored = new FakeSelection();
        try {
            restored.initialize();
            assertThat((Set<?>) restored.status().get("weekIds")).isEmpty();
            assertThat((List<String>) restored.status().get("selectedIds")).containsExactly("r1");
            assertThat(restored.status().get("dirty")).isEqualTo(false);
        } finally { restored.shutdown(); }
        state = json.readValue(path.toFile(), SelectionService.SavedState.class);
        state.week = Arrays.asList(new SelectionService.Ref("Source", "r1"), new SelectionService.Ref("Source", "r1"));
        json.writeValue(path.toFile(), state); String corrupt = Files.readString(path);
        FakeSelection invalid = new FakeSelection();
        try { assertThatThrownBy(invalid::initialize).isInstanceOf(IOException.class); }
        finally { invalid.shutdown(); }
        assertThat(Files.readString(path)).isEqualTo(corrupt);
    }

    void saveFailedJobFixture(Path file) throws IOException {
        SelectionService.SavedState state = json.readValue(file.toFile(), SelectionService.SavedState.class);
        state.job.id = "Source"; state.job.status = "failed"; state.job.running = false; state.job.recipeCount = 1;
        json.writeValue(file.toFile(), state);
    }

    class FakeSelection extends SelectionService {
        volatile boolean block; volatile boolean fail;
        List<String> builtIds;
        CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
        FakeSelection() { super(config, cookbooks, definitions); }
        @Override protected void runBuilder(Path workspace, String bookName) throws IOException, InterruptedException {
            entered.countDown();
            if (block && !release.await(5, TimeUnit.SECONDS)) throw new IOException("Fixture timed out");
            if (fail) throw new IOException("Fixture build failed");
            Path book = workspace.resolve(bookName);
            try (java.util.stream.Stream<Path> paths = Files.list(book.resolve("import"))) {
                builtIds = paths.filter(p -> p.toString().endsWith(".yaml")).map(p -> p.getFileName().toString().replace(".yaml", "")).sorted().collect(Collectors.toList());
            }
            Files.writeString(book.resolve(bookName + ".iso"), "fixture");
            List<CookbookService.RecipeSummary> summaries = new ArrayList<>();
            for (String id : builtIds) summaries.add(summary(id, definitions.read(book.resolve("import").resolve(id + ".yaml")).getName()));
            json.writeValue(book.resolve(bookName + ".json").toFile(), summaries);
            Files.writeString(workspace.resolve("progress.json"), "{\"status\":\"built\"}");
        }
    }
}
