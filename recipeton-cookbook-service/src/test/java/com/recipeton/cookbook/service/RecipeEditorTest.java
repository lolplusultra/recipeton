package com.recipeton.cookbook.service;

import com.recipeton.shared.domain.RecipeDefinition;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.web.server.ResponseStatusException;
import java.math.BigDecimal;
import java.nio.file.*;
import java.util.*;
import static org.assertj.core.api.Assertions.*;

class RecipeEditorTest {
    @TempDir Path root;
    RecipeDefinition recipe() {
        RecipeDefinition.RecipeSection section = new RecipeDefinition.RecipeSection();
        section.setName("Gemüse"); section.setIngredients(Arrays.asList("30 g Olivenöl", "1 TL Salz", "Pfeffer nach Geschmack"));
        section.setInstructions(Arrays.asList("Öl zugeben. [2 Sek./Stufe 7] zerkleinern und [3 Min./120°C/Linkslauf/Stufe 1] dünsten.", "Servieren."));
        return new RecipeDefinition().setName("Testgericht").setRecipeYield("2 Portionen").setLocale("de-DE")
                .setDevices(Collections.singletonList("TM5")).setSource("local-test").setAuthor("Test author").setRecipeSections(Collections.singletonList(section));
    }
    @Test void parsesAmountsAndMultipleOrderedCommandsAndKeepsOriginalUntouched() {
        RecipeDefinition original = recipe(); String before = RecipeEditor.fingerprint(original);
        RecipeEditor.Document document = RecipeEditor.describe(original);
        assertThat(document.sections.get(0).ingredients.get(0).amount).isEqualTo("30");
        assertThat(document.sections.get(0).ingredients.get(0).unit).isEqualTo("g");
        List<RecipeEditor.Part> parts = document.sections.get(0).steps.get(0).parts;
        assertThat(parts).hasSize(5);
        assertThat(parts.get(3).command.reverse).isTrue();
        parts.get(1).command.seconds = new BigDecimal("5");
        document.sections.get(0).ingredients.get(0).amount = "40";
        RecipeDefinition edited = RecipeEditor.compile(original, document);
        assertThat(edited.getRecipeSections().get(0).getIngredients().get(0)).isEqualTo("40 g Olivenöl");
        assertThat(edited.getRecipeSections().get(0).getInstructions().get(0)).contains("[5 Sek./Stufe 7]", "[3 Min./120°C/Linkslauf/Stufe 1]");
        assertThat(edited.getAuthor()).isEqualTo("Test author");
        assertThat(RecipeEditor.fingerprint(original)).isEqualTo(before);
    }
    @Test void rejectsUnsupportedMachineValuesAndInjectedCommands() {
        for (String invalid : Arrays.asList("-1", "0.2", "10.5")) {
            RecipeEditor.Document doc = RecipeEditor.describe(recipe()); doc.sections.get(0).steps.get(0).parts.get(1).command.speed = new BigDecimal(invalid);
            assertThatThrownBy(() -> RecipeEditor.compile(recipe(), doc)).isInstanceOf(ResponseStatusException.class);
        }
        RecipeEditor.Document doc = RecipeEditor.describe(recipe()); RecipeEditor.Command command = doc.sections.get(0).steps.get(0).parts.get(1).command;
        command.temperature = "200";
        assertThatThrownBy(() -> RecipeEditor.compile(recipe(), doc)).isInstanceOf(ResponseStatusException.class);
        command.temperature = "off"; command.seconds = new BigDecimal("5941");
        assertThatThrownBy(() -> RecipeEditor.compile(recipe(), doc)).isInstanceOf(ResponseStatusException.class);
        command.seconds = new BigDecimal("5"); doc.sections.get(0).steps.get(0).parts.get(0).text = "[5 Sek./Stufe 99]";
        assertThatThrownBy(() -> RecipeEditor.compile(recipe(), doc)).isInstanceOf(ResponseStatusException.class);
        doc.name = "<img src=x onerror=evil()>";
        assertThatThrownBy(() -> RecipeEditor.compile(recipe(), doc)).isInstanceOf(ResponseStatusException.class);
    }

    @Test void fractionalAmountsAreNotSilentlyTurnedIntoWholeNumbers() {
        RecipeDefinition source = recipe();
        source.getRecipeSections().get(0).setIngredients(Arrays.asList("1/2 TL Salz", "1 1/2 kg Kartoffeln", "1½ EL Öl", "½ TL Zucker"));
        RecipeEditor.Document doc = RecipeEditor.describe(source);
        assertThat(doc.sections.get(0).ingredients).extracting(i -> i.amount).containsExactly("1/2", "1 1/2", "1½", "½");
        assertThat(RecipeEditor.compile(source, doc).getRecipeSections().get(0).getIngredients()).isEqualTo(source.getRecipeSections().get(0).getIngredients());
    }
    @Test void unsupportedOriginalCommandsArePreservedButCannotBeForgedOrDuplicated() {
        RecipeDefinition source = recipe(); source.getRecipeSections().get(0).setInstructions(Collections.singletonList("[2 Sek./Turbo] mixen."));
        RecipeEditor.Document doc = RecipeEditor.describe(source);
        assertThat(doc.warnings).isNotEmpty();
        assertThat(RecipeEditor.compile(source, doc).getRecipeSections().get(0).getInstructions()).containsExactly("[2 Sek./Turbo] mixen.");
        doc.sections.get(0).steps.get(0).parts.get(0).preserved = "[20 Sek./Turbo]";
        assertThatThrownBy(() -> RecipeEditor.compile(source, doc)).isInstanceOf(ResponseStatusException.class);
    }
    @Test void atomicPersonalDraftSurvivesRestartAndResetKeepsHistory() throws Exception {
        RecipeDefinition original = recipe(); RecipeEditStore store = new RecipeEditStore(root);
        RecipeEditor.Document doc = store.document("r1", original); String oldVersion = doc.version; doc.name = "Eigene Suppe";
        RecipeEditor.Document saved = store.save("r1", original, doc);
        assertThat(saved.edited).isTrue(); assertThat(original.getName()).isEqualTo("Testgericht");
        assertThat(new RecipeEditStore(root).document("r1", original).name).isEqualTo("Eigene Suppe");
        assertThatThrownBy(() -> store.save("r1", original, doc)).isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(() -> store.reset("r1", original, oldVersion)).isInstanceOf(ResponseStatusException.class);
        assertThat(store.reset("r1", original, saved.version).edited).isFalse();
        try (java.util.stream.Stream<Path> history = Files.list(root.resolve(".recipe-edit-history"))) { assertThat(history.count()).isEqualTo(1); }
    }
    @Test void newerImportsNeverOverwritePersonalDraftAndInvalidateStaleEditorTokens() throws Exception {
        RecipeDefinition original = recipe(); RecipeEditStore store = new RecipeEditStore(root);
        RecipeEditor.Document doc = store.document("r1", original); doc.name = "Meine Fassung";
        RecipeEditor.Document saved = store.save("r1", original, doc);
        original.setName("Neue Importfassung");
        RecipeEditor.Document fresh = store.document("r1", original);
        assertThat(fresh.name).isEqualTo("Meine Fassung"); assertThat(fresh.sourceChanged).isTrue();
        assertThatThrownBy(() -> store.save("r1", original, saved)).isInstanceOf(ResponseStatusException.class);
        assertThat(store.reset("r1", original, fresh.version).name).isEqualTo("Neue Importfassung");
    }
    @Test void previewWritesNoDraftAndInvalidIdsCannotEscapeStore() throws Exception {
        RecipeEditStore store = new RecipeEditStore(root); RecipeEditor.Document doc = store.document("r1", recipe()); doc.name = "Vorschau";
        assertThat(store.preview("r1", recipe(), doc).preview.getName()).isEqualTo("Vorschau");
        assertThat(root.resolve(".recipe-edits/r1.json")).doesNotExist();
        assertThatThrownBy(() -> store.document("../outside", recipe())).isInstanceOf(ResponseStatusException.class);
    }
}
