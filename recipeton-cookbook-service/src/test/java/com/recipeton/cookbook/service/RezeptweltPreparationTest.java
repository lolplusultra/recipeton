package com.recipeton.cookbook.service;

import com.recipeton.shared.domain.RecipeDefinition;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.*;

import static org.assertj.core.api.Assertions.*;

class RezeptweltPreparationTest {
    private RecipeDefinition recipe(String... instructions) {
        return new RecipeDefinition().setName("Synthetisches Testrezept").setDevices(Arrays.asList("TM31"))
                .setRecipeSections(Arrays.asList(new RecipeDefinition.RecipeSection().setIngredients(Arrays.asList("20 g Salz"))
                        .setInstructions(Arrays.asList(instructions))));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "3 Sekunden Stufe 5 zerkleinern.|[3 Sek./Stufe 5]",
            "10 Sekunden auf Stufe 4 verrühren.|[10 Sek./Stufe 4]",
            "Alles 1 Minute bei 100°C auf Stufe 2 garen.|[1 Min./100°C/Stufe 2]",
            "Alles 10 Min./100°C/Linkslauf/Stufe 1 garen.|[10 Min./100°C/Linkslauf/Stufe 1]",
            "5 Minuten Varoma Stufe 2 garen.|[5 Min./Varoma/Stufe 2]",
            "10 Sek. Stufe 4.|[10 Sek./Stufe 4]",
            "1,5 Minuten Stufe 2,5 mischen.|[1 Min. 30 Sek./Stufe 2.5]",
            "5 Sekunden Stufe 0,5 mischen.|[5 Sek./Stufe 0.5]",
            "1 Minute Linkslauf Sanftrührstufe rühren.|[1 Min./Linkslauf/Stufe 0.3]",
            "10 Sekunden Stufe 4 mit Linkslauf rühren.|[10 Sek./Linkslauf/Stufe 4]",
            "［3 Sek./Stufe 5］|[3 Sek./Stufe 5]",
            "1 Stunde Stufe 1 rühren.|[60 Min./Stufe 1]",
            "99 Minuten bei 37 °C Stufe 1 rühren.|[99 Min./37°C/Stufe 1]"
    })
    void recognizesOnlyExplicitValues(String source, String normalized) {
        RezeptweltPreparation.Result result = RezeptweltPreparation.prepare(recipe(source));
        assertThat(result.commands).hasSize(1);
        assertThat(result.commands.get(0).normalized).isEqualTo(normalized);
        assertThat(result.warnings).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "10–15 Sekunden Stufe 4 mischen.", "10 bis 15 Sekunden Stufe 4 mischen.",
            "10/15 Sekunden Stufe 4 mischen.", "10, 15 Sekunden Stufe 4 mischen.",
            "-10 Sekunden Stufe 4 mischen.", "Nicht 10 Sekunden Stufe 4 mischen.",
            "10 Sekunden Stufe 4 oder 5 mischen.", "10 Sekunden Stufe 4-6 mischen.",
            "Ca. 10 Sekunden Stufe 4 mischen.", "10 Sekunden Stufe 4 bis cremig mischen.",
            "Wenn nötig 10 Sekunden Stufe 4 mischen.", "2x 10 Sekunden Stufe 4 mischen.",
            "10 Sekunden Stufe 4 mischen und wiederholen.",
            "10 Sekunden Stufe 4 ansteigend mischen.", "10 Sekunden Stufe 4,5 bis 6 mischen.",
            "Linkslauf 10 Sekunden Stufe 4 rühren.",
            "1 Minute 30 Sekunden Stufe 4 mischen.", "10 Sekunden Stufe 4 und 5 Sekunden Stufe 2 mischen.",
            "10 Sekunden Stufe 4 bei 100 Grad mischen.", "10 Sekunden Stufe 4 auf 95,5°C mischen.",
            "10 Sekunden Stufe 11 mischen.", "10 Sekunden Stufe 4,2 mischen.",
            "10 Sekunden Stufe 0 mischen.", "10 Sekunden Stufe 4e2 mischen.",
            "10 Minuten 160°C Stufe 2 mischen.", "10 Minuten 42°C Stufe 2 mischen.",
            "100 Minuten Stufe 1 rühren.", "0 Sekunden Stufe 5 mischen.", "0,5 Sekunden Stufe 5 mischen.",
            "999999999999999999999 Minuten Stufe 1 rühren.",
            "10 Sekunden Turbo mischen.", "2 Minuten Teigstufe kneten.",
            "Mit Rührbesen 10 Sekunden Stufe 5 mischen.", "10 Minuten im Ofen bei 180°C backen.",
            "10 Sekunden Stufe 5 (Symbol im Original prüfen) mischen.",
            "10 Sekunden mischen.", "Stufe 5 mischen.", "Wie zuvor 10 Sekunden mischen.",
            ">10 Sekunden Stufe 4 mischen.", "≤10 Sekunden Stufe 4 mischen.",
            "~10 Sekunden Stufe 4 mischen.", "5+10 Sekunden Stufe 4 mischen.",
            "Mehr als 10 Sekunden Stufe 4 mischen.", "Unter 10 Sekunden Stufe 4 mischen.",
            "10 Sekunden Stufe 4 mischen?", "10 Sekunden Stufe 4?",
            "[Turbo]", "［unbekannter Befehl］"
    })
    void leavesUnsupportedOrAmbiguousSettingsManual(String source) {
        RezeptweltPreparation.Result result = RezeptweltPreparation.prepare(recipe(source));
        assertThat(result.commands).isEmpty();
        assertThat(result.recipe.getRecipeSections().get(0).getInstructions().get(0))
                .isEqualTo(source.replace('[', '［').replace(']', '］'));
    }

    @Test void doesNotTurnMeatQuantityOrMarinatingTimeIntoMotorSettings() {
        RecipeDefinition original = recipe("Zwiebeln 3 Sekunden Stufe 5 zerkleinern.",
                "Alles 10 Sekunden Stufe 4 verrühren.",
                "Bier zugeben. Nochmals für 10 Sekunden auf Stufe 4 verrühren. Für ca. 1,5 kg Fleisch, einen Tag im Kühlschrank oder in einer Schüssel marinieren.");
        original.setHints(Arrays.asList("Originalmodell: TM31", "Keine automatischen Motor-, Zeit- oder Heizeinstellungen. Alt."));
        RezeptweltPreparation.Result result = RezeptweltPreparation.prepare(original);
        assertThat(result.commands).extracting(c -> c.seconds).containsExactly(3, 10, 10);
        assertThat(result.commands).extracting(c -> c.step).containsExactly(1, 2, 3);
        assertThat(result.warnings).isEmpty();
        assertThat(result.recipe.getRecipeSections().get(0).getInstructions().get(2)).contains("1,5 kg", "einen Tag", "Kühlschrank", "[10 Sek./Stufe 4]");
        assertThat(original.getDevices()).containsExactly("TM31");
        assertThat(original.getRecipeSections().get(0).getInstructions().get(0)).doesNotContain("[");
        assertThat(result.recipe.getDevices()).containsExactly("TM5");
        assertThat(result.originalDevices).containsExactly("TM31");
        assertThat(result.recipe.getRecipeSections().get(0).getIngredients()).containsExactly("20 g Salz");
        assertThat(result.recipe.getHints()).noneMatch(h -> h.startsWith("Keine automatischen"));
    }

    @Test void reportsManualWarningsWithoutRemovingSourceInstructions() {
        RezeptweltPreparation.Result result = RezeptweltPreparation.prepare(recipe("10–15 Sekunden Stufe 4 mischen.", "Umfüllen.", "Stufe 2 rühren."));
        assertThat(result.warnings).extracting(w -> w.step).containsExactly(1, 3);
        assertThat(result.recipe.getRecipeSections().get(0).getInstructions()).hasSize(3);
    }
}
