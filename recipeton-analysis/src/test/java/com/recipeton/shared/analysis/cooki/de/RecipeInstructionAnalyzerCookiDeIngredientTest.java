package com.recipeton.shared.analysis.cooki.de;

import com.recipeton.shared.analysis.configuration.cooki.RecipeAnalyzerCookiDeConfiguration;
import com.recipeton.shared.analysis.test.support.RecipetonAnalyzerTestAssertTrait;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static com.recipeton.shared.analysis.domain.RecipeInstructionTag.*;

class RecipeInstructionAnalyzerCookiDeIngredientTest implements RecipetonAnalyzerTestAssertTrait {
    private final RecipeAnalyzerCookiDeConfiguration configuration = new RecipeAnalyzerCookiDeConfiguration();

    @Test
    void inflectedColourNamesDistinguishTheTwoAsparagusIngredients() {
        var ingredients = createRecipeIngredientAnalyses(configuration, "450 g weißer Spargel", "350 g grüner Spargel");
        var steps = createRecipeInstructionAnalyzer(configuration).analyze(List.of(
                "Varoma-Behälter aufsetzen, weißen Spargel einwiegen.",
                "Varoma-Einlegeboden einsetzen, grünen Spargel einwiegen."), ingredients);
        var weighing = steps.stream().filter(step -> step.isTagPresent(DO_WEIGH)).toList();
        assertThat(weighing).hasSize(2);
        assertThat(weighing.get(0).streamRecipeIngredientTerms().filter(term -> term.isConclusive()))
                .singleElement().satisfies(term -> assertThat(term.getIngredient()).isSameAs(ingredients.get(0)));
        assertThat(weighing.get(1).streamRecipeIngredientTerms().filter(term -> term.isConclusive()))
                .singleElement().satisfies(term -> assertThat(term.getIngredient()).isSameAs(ingredients.get(1)));
    }

    @Test
    void explicitReweighingKeepsTheWrittenAmountEvenAfterAnEarlierUse() {
        var ingredients = createRecipeIngredientAnalyses(configuration, "50 g Wasser");
        var steps = createRecipeInstructionAnalyzer(configuration).analyze(List.of(
                "Wasser in den Mixtopf geben.", "Eine Schüssel auf den Mixtopfdeckel stellen.", "50 g Wasser einwiegen."), ingredients);
        assertThat(steps.get(2).streamRecipeIngredientTerms().filter(term -> term.isConclusive()))
                .singleElement().satisfies(term -> assertThat(term.getMagnitudeFromValue()).isEqualByComparingTo("50"));
    }

    @Test
    void cutNamesRequireTheDeclaredPreparationAndPreserveLocalGramAmounts() {
        var ingredients = createRecipeIngredientAnalyses(configuration,
                "450 g Brokkoli, in kleinen Röschen", "400 g Kartoffeln, in Würfeln");
        var steps = createRecipeInstructionAnalyzer(configuration).analyze(List.of(
                "Varoma-Behälter aufsetzen, 250 g Brokkoliröschen einwiegen.",
                "Kartoffelwürfel einwiegen."), ingredients);
        for (var step : steps) {
            assertThat(step.streamRecipeIngredientTerms().filter(term -> term.isConclusive())).hasSize(1);
        }
        assertThat(steps.get(0).streamRecipeIngredientTerms().filter(term -> term.isConclusive()))
                .singleElement().satisfies(term -> assertThat(term.getMagnitudeFromValue()).isEqualByComparingTo("250"));
        var uncut = createRecipeIngredientAnalyses(configuration, "450 g Brokkoli");
        var unknown = createRecipeInstructionAnalyzer(configuration).analyze(List.of("Brokkoliröschen einwiegen."), uncut);
        assertThat(unknown.get(0).streamRecipeIngredientTerms().filter(term -> term.isConclusive())).isEmpty();
    }

    @Test
    void setAndPutVesselWordingsBothEstablishOnTopWeighing() {
        for (String placement : List.of("Ein Schälchen auf den Mixtopf stellen.",
                "Gareinsatz auf den Mixtopfdeckel setzen.", "Eine Schüssel aufsetzen.")) {
            var ingredients = createRecipeIngredientAnalyses(configuration, "150 g Belugalinsen");
            var steps = createRecipeInstructionAnalyzer(configuration).analyze(List.of(placement, "Linsen einwiegen."), ingredients);
            var weighing = steps.stream().filter(step -> step.isTagPresent(DO_WEIGH)).findFirst().orElseThrow();
            assertThat(weighing.isTagPresent(FOCUS_ON_TOP)).as(placement).isTrue();
            assertThat(weighing.streamRecipeIngredientTerms().filter(term -> term.isConclusive()))
                    .singleElement().satisfies(term -> assertThat(term.getMagnitudeFromValue()).isEqualByComparingTo("150"));
        }
    }

    @Test
    void weighingCanUseTheOnlyMassDenominatedOilButNeverGuessBetweenTwoMassAmounts() {
        var ingredients = createRecipeIngredientAnalyses(configuration, "2 EL Olivenöl", "140 g Olivenöl");
        var steps = createRecipeInstructionAnalyzer(configuration).analyze(List.of(
                "Eine Kanne auf den Mixtopfdeckel stellen.", "Öl einwiegen.", "Öl in den Mixtopf geben."), ingredients);
        assertThat(steps.get(1).streamRecipeIngredientTerms().filter(term -> term.isConclusive()))
                .singleElement().satisfies(term -> assertThat(term.getMagnitudeFromValue()).isEqualByComparingTo("140"));
        var ambiguous = createRecipeIngredientAnalyses(configuration, "50 g Olivenöl", "100 g Rapsöl");
        var unknown = createRecipeInstructionAnalyzer(configuration).analyze(List.of(
                "Eine Kanne auf den Mixtopfdeckel stellen.", "Öl einwiegen."), ambiguous);
        assertThat(unknown.get(1).streamRecipeIngredientTerms().filter(term -> term.isConclusive())).isEmpty();
        var qualified = createRecipeIngredientAnalyses(configuration, "100 g Belugalinsen", "150 g rote Linsen");
        var mixed = createRecipeInstructionAnalyzer(configuration).analyze(List.of(
                "Eine Schüssel auf den Mixtopfdeckel stellen.", "Linsen einwiegen."), qualified);
        assertThat(mixed.get(1).streamRecipeIngredientTerms().filter(term -> term.isConclusive()))
                .noneSatisfy(term -> assertThat(term.getIngredient()).isSameAs(qualified.get(0)));
    }

    @Test
    void qualifiedOilWeighingDoesNotRestoreTheRejectedSpoonMatchOrOverrideAnExplicitUnit() {
        var ingredients = createRecipeIngredientAnalyses(configuration, "2 EL natives Olivenöl", "70 g natives Olivenöl");
        var steps = createRecipeInstructionAnalyzer(configuration).analyze(List.of(
                "Eine Kanne auf den Mixtopfdeckel stellen.", "Olivenöl einwiegen."), ingredients);
        assertThat(steps.get(1).streamRecipeIngredientTerms().filter(term -> term.isConclusive()))
                .singleElement().satisfies(term -> assertThat(term.getMagnitudeFromValue()).isEqualByComparingTo("70"));
        var explicit = createRecipeIngredientAnalyses(configuration, "2 EL natives Olivenöl", "70 g natives Olivenöl");
        var spoon = createRecipeInstructionAnalyzer(configuration).analyze(List.of(
                "Eine Kanne auf den Mixtopfdeckel stellen.", "2 EL Öl einwiegen."), explicit);
        assertThat(spoon.get(1).streamRecipeIngredientTerms().filter(term -> term.isConclusive()))
                .noneSatisfy(term -> assertThat(term.getIngredient().isWeighted()).isTrue());
    }

    @Test
    void distinctEggAndJuiceIngredientsDoNotProduceDetachedDuplicates() {
        var ingredients = createRecipeIngredientAnalyses(configuration,
                "1 Ei", "2 Eier", "20 g Orangensaft", "1 TL Orangenschale", "10 g Olivenöl");
        var steps = createRecipeInstructionAnalyzer(configuration).analyze(List.of(
                "Ei, Orangensaft und Öl in den Mixtopf geben.",
                "Eier und Orangenschale zugeben."), ingredients);
        assertThat(steps.stream().flatMap(step -> step.streamRecipeIngredientTerms()).filter(term -> term.isDetachedMatch()))
                .as("terms: %s", steps.stream().map(step -> step.streamRecipeIngredientTerms().map(term -> term + " / " + term.getMatch()).toList()).toList())
                .isEmpty();
    }

    @Test
    void juiceAndPeelInOneAdditionKeepBothOriginalQuantities() {
        var ingredients = createRecipeIngredientAnalyses(configuration,
                "70 g Zucker", "180 g Orangensaft", "1 EL geriebene Orangenschale", "1 Prise Salz", "30 g Orangeat");
        var steps = createRecipeInstructionAnalyzer(configuration).analyze(
                List.of("Orangeat in den Mixtopf geben.", "Zucker, Orangensaft, Orangenschale und Salz zugeben."), ingredients);
        assertThat(steps.get(1).streamRecipeIngredientTerms().filter(term -> term.isDetachedMatch()))
                .as("terms: %s", steps.get(1).streamRecipeIngredientTerms().map(term -> term + " / " + term.getMatch()).toList())
                .isEmpty();
        assertThat(steps.get(1).streamRecipeIngredientTerms().filter(term -> term.isConclusive())).hasSize(4);
    }

    @Test
    void weighingIntoAnAccessoryOnTheLidUsesTheScaleButDoesNotInventAMainBowlAddition() {
        for (String accessory : List.of("Eine Schüssel", "Ein Schälchen", "Eine Kanne", "Ein Kännchen", "Gareinsatz")) {
            var ingredients = createRecipeIngredientAnalyses(configuration, "140 g Langkornreis");
            var steps = createRecipeInstructionAnalyzer(configuration).analyze(List.of(
                    accessory + " auf den Mixtopfdeckel stellen.", "Reis einwiegen."), ingredients);
            var weighing = steps.stream().filter(step -> step.isTagPresent(DO_WEIGH)).findFirst().orElseThrow();
            assertThat(weighing.isTagPresent(FOCUS_ON_TOP)).as(accessory).isTrue();
            assertThat(weighing.isTagPresent(FOCUS_MAIN)).isFalse();
            assertThat(weighing.streamRecipeIngredientTerms().filter(term -> term.isConclusive()))
                    .singleElement().satisfies(term -> assertThat(term.getMagnitudeFromValue()).isEqualByComparingTo("140"));
        }
    }

    @Test
    void puttingDownTheAccessoryStopsTheOnTopWeighingContext() {
        var ingredients = createRecipeIngredientAnalyses(configuration, "140 g Reis", "100 g Mehl");
        var steps = createRecipeInstructionAnalyzer(configuration).analyze(List.of(
                "Eine Schüssel auf den Mixtopfdeckel stellen.", "Reis einwiegen.",
                "Schüssel absetzen.", "Mehl einwiegen."), ingredients);
        var weighing = steps.stream().filter(step -> step.getText().equals("Mehl einwiegen")).findFirst().orElseThrow();
        assertThat(weighing.isTagsAnyPresent(FOCUS_ON_TOP, FOCUS_MAIN)).isFalse();
    }

    @Test
    void basketInsertionEstablishesAnInternalWeighingLocationEvenAtTheBeginning() {
        var ingredients = createRecipeIngredientAnalyses(configuration, "140 g Reis");
        var steps = createRecipeInstructionAnalyzer(configuration).analyze(
                List.of("Gareinsatz einsetzen.", "Reis einwiegen."), ingredients);
        var weighing = steps.stream().filter(step -> step.isTagPresent(DO_WEIGH)).findFirst().orElseThrow();
        assertThat(weighing.isTagPresent(FOCUS_MAIN)).isTrue();
        assertThat(weighing.streamRecipeIngredientTerms().filter(term -> term.isConclusive())).hasSize(1);
    }

    @Test
    void exactIngredientNamesBeatLongerFuzzyMatchesAndShortAliasesNeverMatchInsideOtherWords() {
        var ingredients = createRecipeIngredientAnalyses(configuration,
                "3 Eigelb", "40 g Weißwein", "180 g weißer Rundkornreis", "2 Eier");
        var steps = createRecipeInstructionAnalyzer(configuration).analyze(List.of(
                "Weißwein und Eigelb in den Mixtopf geben.",
                "Eine Schüssel auf den Mixtopfdeckel stellen.", "Reis einwiegen.",
                "Eier in den Mixtopf geben."), ingredients);
        assertThat(steps.stream().flatMap(step -> step.streamRecipeIngredientTerms()).filter(term -> term.isDetachedMatch())).isEmpty();
        var weighing = steps.stream().filter(step -> step.isTagPresent(DO_WEIGH)).findFirst().orElseThrow();
        assertThat(weighing.streamRecipeIngredientTerms().filter(term -> term.isConclusive()))
                .singleElement().satisfies(term -> assertThat(term.getIngredient().getIngredientNotation()).isEqualTo("weißer Rundkornreis"));
    }

    @Test
    void distinctEggPartsAndCitrusZestsCannotStealEachOthersPositions() {
        var ingredients = createRecipeIngredientAnalyses(configuration,
                "2 Eier, ganz", "3 Eigelbe", "40 g Zitronensaft", "1 TL Zitronenschalenzesten");
        var steps = createRecipeInstructionAnalyzer(configuration).analyze(
                List.of("Eier, Eigelb, Zitronensaft und Zitronenzesten in den Mixtopf geben."), ingredients);
        assertThat(steps.get(0).streamRecipeIngredientTerms().filter(term -> term.isDetachedMatch())).isEmpty();
        assertThat(steps.get(0).streamRecipeIngredientTerms().filter(term -> term.isConclusive())).hasSize(4);
        assertThat(steps.get(0).streamRecipeIngredientTerms().filter(term -> term.getIngredient() == ingredients.get(0)))
                .singleElement().satisfies(term -> assertThat(term.getMatch().getText()).startsWith("Eier"));
    }

    @Test
    void repeatedNamedIngredientUsesItsOwnOccurrencesInsteadOfAFuzzyNeighbour() {
        var ingredients = createRecipeIngredientAnalyses(configuration,
                "30 g Portwein, rot", "80 g Portwein, rot", "120 g Rotwein");
        var steps = createRecipeInstructionAnalyzer(configuration).analyze(List.of(
                "Portwein in den Mixtopf geben.", "Portwein und Rotwein zugeben."), ingredients);
        assertThat(steps.stream().flatMap(step -> step.streamRecipeIngredientTerms()).filter(term -> term.isDetachedMatch())).isEmpty();
        assertThat(steps.get(0).streamRecipeIngredientTerms().filter(term -> term.isConclusive()))
                .singleElement().satisfies(term -> assertThat(term.getMagnitudeFromValue()).isEqualByComparingTo("30"));
        assertThat(steps.get(1).streamRecipeIngredientTerms().filter(term -> term.isConclusive())).hasSize(2);
    }

    @Test
    void explicitAmountsTakePrecedenceOverIngredientListOrder() {
        var ingredients = createRecipeIngredientAnalyses(configuration, "30 g Portwein", "80 g Portwein");
        var steps = createRecipeInstructionAnalyzer(configuration).analyze(List.of(
                "80 g Portwein in den Mixtopf geben.", "30 g Portwein zugeben."), ingredients);
        assertThat(steps.get(0).streamRecipeIngredientTerms().filter(term -> term.isConclusive()))
                .singleElement().satisfies(term -> assertThat(term.getMagnitudeFromValue()).isEqualByComparingTo("80"));
        assertThat(steps.get(1).streamRecipeIngredientTerms().filter(term -> term.isConclusive()))
                .singleElement().satisfies(term -> assertThat(term.getMagnitudeFromValue()).isEqualByComparingTo("30"));
    }

    @Test
    void fallbackPartsDoNotOverrideAnExplicitJuiceOrEggReference() {
        var ingredients = createRecipeIngredientAnalyses(configuration,
                "1 Bio-Zitrone, abgeriebene Schale", "25 g Zitronensaft", "4 Eier");
        var steps = createRecipeInstructionAnalyzer(configuration).analyze(
                List.of("Zitronenschale, Zitronensaft, Eier und Eigelb in den Mixtopf geben."), ingredients);
        assertThat(steps.get(0).streamRecipeIngredientTerms()
                .filter(term -> term.isDetachedMatch())
                .map(term -> term.getIngredient().getIngredientNotation()))
                .doesNotContain("Zitronensaft", "Eier");
        assertThat(steps.get(0).streamRecipeIngredientTerms().filter(term -> term.isConclusive() && term.getIngredient() == ingredients.get(1)))
                .singleElement().satisfies(term -> assertThat(term.getMatch().getText()).startsWith("Zitronensaft"));
        assertThat(steps.get(0).streamRecipeIngredientTerms().filter(term -> term.isConclusive() && term.getIngredient() == ingredients.get(2)))
                .singleElement().satisfies(term -> assertThat(term.getMatch().getText()).startsWith("Eier"));
    }

    @Test
    void shortOilAliasDoesNotCreateAnAdditionalUnquantifiedIngredient() {
        var ingredients = createRecipeIngredientAnalyses(configuration,
                "800 g Wasser", "1 TL Salz", "15 g Olivenöl (optional)");
        var steps = createRecipeInstructionAnalyzer(configuration).analyze(
                List.of("Wasser, Salz und Öl in den Mixtopf geben."), ingredients);
        assertThat(steps).hasSize(1);
        assertThat(steps.get(0).streamRecipeIngredientTerms().filter(term -> term.isConclusive()))
                .as("ingredient matches: %s", steps.get(0).streamRecipeIngredientTerms().map(term -> term.getMatch()).toList())
                .hasSize(3)
                .allSatisfy(term -> assertThat(term.isDetachedMatch()).isFalse());
        assertThat(steps.get(0).isTagPresent(IS_INGREDIENT_POTENTIAL_MISMATCH)).isFalse();
    }

    @Test
    void shortEggNameDoesNotCreateAnAdditionalIngredientButUnknownOilStillDoes() {
        var ingredients = createRecipeIngredientAnalyses(configuration, "1 Ei");
        var steps = createRecipeInstructionAnalyzer(configuration).analyze(
                List.of("Ei und Öl in den Mixtopf geben."), ingredients);
        assertThat(steps.get(0).streamRecipeIngredientTerms().filter(term -> term.isConclusive()))
                .hasSize(2);
        assertThat(steps.get(0).streamRecipeIngredientTerms().filter(term -> term.isDetachedMatch()))
                .singleElement().satisfies(term -> assertThat(term.getIngredient().getIngredientNotation()).isEqualTo("Öl"));
        assertThat(steps.get(0).isTagPresent(IS_INGREDIENT_POTENTIAL_MISMATCH)).isTrue();
    }

    @Test
    void weighingAfterInsertingBasketKeepsTheRiceAmountAndMixingBowlContext() {
        var ingredients = createRecipeIngredientAnalyses(configuration, "800 g Wasser", "60 - 280 g Langkornreis");
        var steps = createRecipeInstructionAnalyzer(configuration).analyze(List.of(
                "Wasser in den Mixtopf geben.", "Gareinsatz einhängen.",
                "Reis einwiegen.", "Reis auf einen Teller geben."), ingredients);
        var weighing = steps.stream().filter(step -> step.getText().equals("Reis einwiegen")).findFirst().orElseThrow();
        assertThat(weighing.isTagPresent(DO_WEIGH)).isTrue();
        assertThat(weighing.isTagPresent(FOCUS_MAIN)).isTrue();
        assertThat(weighing.streamRecipeIngredientTerms().filter(term -> term.isConclusive()))
                .singleElement().satisfies(term -> {
                    assertThat(term.isDetachedMatch()).isFalse();
                    assertThat(term.getIngredient().isWeighted()).isTrue();
                    assertThat(term.getMagnitudeFromValue()).isEqualByComparingTo("60");
                    assertThat(term.getMagnitudeToValue()).isEqualByComparingTo("280");
                });
        assertThat(steps.get(steps.size() - 1).streamRecipeIngredientTerms().filter(term -> term.isConclusive())).isEmpty();
        assertThat(steps.get(steps.size() - 1).isTagPresent(FOCUS_EXTERNAL)).isTrue();
    }

    @Test
    void weighingWithoutAnyKnownLocationDoesNotInventAMixingBowlContext() {
        var ingredients = createRecipeIngredientAnalyses(configuration, "100 g Reis");
        var steps = createRecipeInstructionAnalyzer(configuration).analyze(List.of("Reis einwiegen."), ingredients);
        assertThat(steps.get(0).isTagPresent(DO_WEIGH)).isTrue();
        assertThat(steps.get(0).isTagsAnyPresent(FOCUS_MAIN, FOCUS_ON_TOP)).isFalse();
    }

    @Test
    void explicitExternalWeighingAndExternalContextNeverInheritAnOlderMixingBowl() {
        var ingredients = createRecipeIngredientAnalyses(configuration, "800 g Wasser", "100 g Reis", "20 g Zucker");
        var steps = createRecipeInstructionAnalyzer(configuration).analyze(List.of(
                "Wasser in den Mixtopf geben.", "Reis in eine Servierschüssel einwiegen.",
                "Zucker einwiegen."), ingredients);
        assertThat(steps.get(1).isTagPresent(FOCUS_EXTERNAL)).isTrue();
        for (var step : steps.subList(1, steps.size())) {
            assertThat(step.isTagPresent(DO_WEIGH)).isTrue();
            assertThat(step.isTagsAnyPresent(FOCUS_MAIN, FOCUS_ON_TOP)).isFalse();
        }
    }

    @Test
    void commonShortNamesReferToTheirUnambiguousOriginalIngredient() {
        var ingredients = createRecipeIngredientAnalyses(configuration,
                "30 g Olivenöl", "1 Knoblauchzehe", "3 Paprikaschoten", "300 g Rundkornreis");
        var steps = createRecipeInstructionAnalyzer(configuration).analyze(List.of(
                "Öl und Knoblauch in den Mixtopf geben.", "Paprika in den Mixtopf zugeben.", "Reis einwiegen."), ingredients);
        assertThat(createRecipeIngredientAnalyzer(configuration).findIngredientsByUnmatched(ingredients, steps)).isEmpty();
        assertThat(ingredients.get(0).getIngredientNotation()).isEqualTo("Olivenöl");
        assertThat(ingredients.get(0).getMagnitudeFromValue()).isEqualByComparingTo("30");
    }

    @Test
    void genericOilMustNotChooseBetweenTwoDifferentOils() {
        var ingredients = createRecipeIngredientAnalyses(configuration, "30 g Olivenöl", "20 g Distelöl");
        var steps = createRecipeInstructionAnalyzer(configuration).analyze(List.of("Öl in den Mixtopf geben."), ingredients);
        assertThat(createRecipeIngredientAnalyzer(configuration).findIngredientsByUnmatched(ingredients, steps)).hasSize(2);
    }

    @Test
    void ingredientMadeOnlyOfStopWordsDoesNotCrashOrAcquireAnInventedMatch() {
        var ingredients = createRecipeIngredientAnalyses(configuration, "1 etwas");
        var steps = createRecipeInstructionAnalyzer(configuration).analyze(List.of("Wasser in den Mixtopf geben."), ingredients);
        assertThat(createRecipeIngredientAnalyzer(configuration).findIngredientsByUnmatched(ingredients, steps)).hasSize(1);
    }

    @Test
    void flourAndScrapedVanillaMarkKeepTheirOriginalAmountAndPreparation() {
        var ingredients = createRecipeIngredientAnalyses(configuration,
                "170 g Dinkelmehl", "½ Vanilleschote, Mark ausgekratzt");
        var steps = createRecipeInstructionAnalyzer(configuration).analyze(List.of(
                "Vanillemark in den Mixtopf geben.", "Mehl zugeben."), ingredients);
        assertThat(createRecipeIngredientAnalyzer(configuration).findIngredientsByUnmatched(ingredients, steps)).isEmpty();
        assertThat(ingredients.get(0).getMagnitudeFromValue()).isEqualByComparingTo("170");
        assertThat(ingredients.get(1).getMagnitudeFromValue()).isEqualByComparingTo("0.5");
        assertThat(ingredients.get(1).getPreparation()).isEqualTo("Mark ausgekratzt");
    }

    @Test
    void vanillaPodWithoutExplicitMarkPreparationRemainsUnmatched() {
        var ingredients = createRecipeIngredientAnalyses(configuration, "½ Vanilleschote");
        var steps = createRecipeInstructionAnalyzer(configuration).analyze(List.of("Vanillemark in den Mixtopf geben."), ingredients);
        assertThat(createRecipeIngredientAnalyzer(configuration).findIngredientsByUnmatched(ingredients, steps)).hasSize(1);
    }

    @Test
    void oneGenericFlourStepUsesAllDeclaredFlours() {
        var ingredients = createRecipeIngredientAnalyses(configuration, "170 g Dinkelmehl", "30 g Hartweizenmehl", "30 g Weizenmehl");
        var steps = createRecipeInstructionAnalyzer(configuration).analyze(List.of("Mehl zugeben."), ingredients);
        assertThat(createRecipeIngredientAnalyzer(configuration).findIngredientsByUnmatched(ingredients, steps)).isEmpty();
        assertThat(extractRecipeIngredientTermNotations(steps.get(0))).contains("Dinkelmehl", "Hartweizenmehl", "Weizenmehl");
    }

    @Test
    void multipleGenericFlourStepsDoNotGuessWhichFlourBelongsWhere() {
        var ingredients = createRecipeIngredientAnalyses(configuration, "170 g Dinkelmehl", "30 g Weizenmehl");
        var steps = createRecipeInstructionAnalyzer(configuration).analyze(List.of("Mehl zugeben.", "Restliches Mehl zugeben."), ingredients);
        assertThat(createRecipeIngredientAnalyzer(configuration).findIngredientsByUnmatched(ingredients, steps)).hasSize(2);
    }

    @Test
    void genericFlourRefersToTheOnlyDeclaredWheatFlour() {
        var ingredients = createRecipeIngredientAnalyses(configuration, "50 g Weizenmehl");
        var steps = createRecipeInstructionAnalyzer(configuration).analyze(List.of("Mehl zugeben."), ingredients);
        assertThat(createRecipeIngredientAnalyzer(configuration).findIngredientsByUnmatched(ingredients, steps)).isEmpty();
    }

    @Test
    void eggPartsReferToOneDeclaredSeparatedEgg() {
        var ingredients = createRecipeIngredientAnalyses(configuration, "1 Ei, getrennt");
        var steps = createRecipeInstructionAnalyzer(configuration).analyze(List.of(
                "Eigelb in den Mixtopf geben.", "Eiweiß zugeben."), ingredients);
        assertThat(createRecipeIngredientAnalyzer(configuration).findIngredientsByUnmatched(ingredients, steps)).isEmpty();
    }

    @Test
    void separatelyDeclaredEggIngredientsKeepTheirExactReferences() {
        var ingredients = createRecipeIngredientAnalyses(configuration, "1 Ei", "2 Eier", "1 Eigelb", "1 Eiweiß");
        var steps = createRecipeInstructionAnalyzer(configuration).analyze(List.of(
                "Ei in den Mixtopf geben.",
                "Eier zugeben.",
                "Eigelb zugeben.",
                "Eiweiß zugeben."), ingredients);
        assertThat(createRecipeIngredientAnalyzer(configuration).findIngredientsByUnmatched(ingredients, steps)).isEmpty();
    }

    @Test
    void indefiniteArticleAndGreasingDoNotMatchEgg() {
        var ingredients = createRecipeIngredientAnalyses(configuration, "1 Ei");
        var steps = createRecipeInstructionAnalyzer(configuration).analyze(List.of("Eine Form einfetten."), ingredients);
        assertThat(createRecipeIngredientAnalyzer(configuration).findIngredientsByUnmatched(ingredients, steps)).hasSize(1);
    }

    @Test
    void juicePeelAndZestReferToOneDeclaredPreparedLemon() {
        var ingredients = createRecipeIngredientAnalyses(configuration,
                "1 Zitrone, Schale dünn abgeschält, Saft ausgepresst");
        var steps = createRecipeInstructionAnalyzer(configuration).analyze(List.of(
                "Zitronenschale in den Mixtopf geben.",
                "Zitronensaft und Zitronenabrieb zugeben."), ingredients);
        assertThat(createRecipeIngredientAnalyzer(configuration).findIngredientsByUnmatched(ingredients, steps)).isEmpty();
    }

    @Test
    void separatelyDeclaredLemonIngredientsKeepTheirExactReferences() {
        var ingredients = createRecipeIngredientAnalyses(configuration, "1 Zitrone", "30 g Zitronensaft");
        var steps = createRecipeInstructionAnalyzer(configuration).analyze(List.of(
                "Zitrone in den Mixtopf geben.",
                "Zitronensaft zugeben."), ingredients);
        assertThat(createRecipeIngredientAnalyzer(configuration).findIngredientsByUnmatched(ingredients, steps)).isEmpty();
    }

    @Test
    void lemonBalmDoesNotReferToLemon() {
        var ingredients = createRecipeIngredientAnalyses(configuration, "1 Zitrone");
        var steps = createRecipeInstructionAnalyzer(configuration).analyze(List.of("Zitronenmelisse zugeben."), ingredients);
        assertThat(createRecipeIngredientAnalyzer(configuration).findIngredientsByUnmatched(ingredients, steps)).hasSize(1);
    }

    @Test
    void juicePeelAndZestReferToOneDeclaredPreparedLime() {
        var ingredients = createRecipeIngredientAnalyses(configuration,
                "1 Limette, Schale dünn abgeschält, Saft ausgepresst");
        var steps = createRecipeInstructionAnalyzer(configuration).analyze(List.of(
                "Limettenschale in den Mixtopf geben.",
                "Limettensaft und Limettenabrieb zugeben."), ingredients);
        assertThat(createRecipeIngredientAnalyzer(configuration).findIngredientsByUnmatched(ingredients, steps)).isEmpty();
    }

    @Test
    void separatelyDeclaredLimeIngredientsKeepTheirExactReferences() {
        var ingredients = createRecipeIngredientAnalyses(configuration, "1 Limette", "30 g Limettensaft");
        var steps = createRecipeInstructionAnalyzer(configuration).analyze(List.of(
                "Limette in den Mixtopf geben.",
                "Limettensaft zugeben."), ingredients);
        assertThat(createRecipeIngredientAnalyzer(configuration).findIngredientsByUnmatched(ingredients, steps)).isEmpty();
    }

    @Test
    void juicePeelAndZestReferToOneDeclaredPreparedOrange() {
        var ingredients = createRecipeIngredientAnalyses(configuration,
                "1 Orange, Schale dünn abgeschält, Saft ausgepresst");
        var steps = createRecipeInstructionAnalyzer(configuration).analyze(List.of(
                "Orangenschale in den Mixtopf geben.",
                "Orangensaft und Orangenabrieb zugeben."), ingredients);
        assertThat(createRecipeIngredientAnalyzer(configuration).findIngredientsByUnmatched(ingredients, steps)).isEmpty();
    }

    @Test
    void separatelyDeclaredOrangeIngredientsKeepTheirExactReferences() {
        var ingredients = createRecipeIngredientAnalyses(configuration, "1 Orange", "30 g Orangensaft");
        var steps = createRecipeInstructionAnalyzer(configuration).analyze(List.of(
                "Orange in den Mixtopf geben.",
                "Orangensaft zugeben."), ingredients);
        assertThat(createRecipeIngredientAnalyzer(configuration).findIngredientsByUnmatched(ingredients, steps)).isEmpty();
    }

    @Test
    void genericYogurtRefersToTheOnlyDeclaredNaturalYogurt() {
        var ingredients = createRecipeIngredientAnalyses(configuration, "250 g Naturjoghurt");
        var steps = createRecipeInstructionAnalyzer(configuration).analyze(List.of("Joghurt zugeben."), ingredients);
        assertThat(createRecipeIngredientAnalyzer(configuration).findIngredientsByUnmatched(ingredients, steps)).isEmpty();
    }

    @Test
    void genericYogurtDoesNotChooseBetweenDifferentYogurts() {
        var ingredients = createRecipeIngredientAnalyses(configuration, "250 g Naturjoghurt", "100 g Kokosjoghurt");
        var steps = createRecipeInstructionAnalyzer(configuration).analyze(List.of("Joghurt zugeben."), ingredients);
        assertThat(createRecipeIngredientAnalyzer(configuration).findIngredientsByUnmatched(ingredients, steps)).hasSize(2);
    }

    @Test
    void genericChocolateRefersToTheOnlyDeclaredDarkChocolate() {
        var ingredients = createRecipeIngredientAnalyses(configuration, "200 g Zartbitter-Schokolade, in Stücken");
        var steps = createRecipeInstructionAnalyzer(configuration).analyze(List.of("Schokolade zugeben."), ingredients);
        assertThat(createRecipeIngredientAnalyzer(configuration).findIngredientsByUnmatched(ingredients, steps)).isEmpty();
    }

    @Test
    void genericChocolateDoesNotChooseBetweenDifferentChocolates() {
        var ingredients = createRecipeIngredientAnalyses(configuration,
                "200 g Zartbitter-Schokolade", "100 g Vollmilch-Schokolade");
        var steps = createRecipeInstructionAnalyzer(configuration).analyze(List.of("Schokolade zugeben."), ingredients);
        assertThat(createRecipeIngredientAnalyzer(configuration).findIngredientsByUnmatched(ingredients, steps)).hasSize(2);
    }

    @Test
    void walnutsReferToTheOnlyDeclaredWalnutHalvesAndNotWalnutOil() {
        var ingredients = createRecipeIngredientAnalyses(configuration, "80 g Walnusshälften", "20 g Walnussöl");
        var steps = createRecipeInstructionAnalyzer(configuration).analyze(List.of(
                "Walnüsse zerkleinern.", "Walnussöl zugeben."), ingredients);
        assertThat(createRecipeIngredientAnalyzer(configuration).findIngredientsByUnmatched(ingredients, steps)).isEmpty();
    }

    @Test
    void walnutsDoNotChooseBetweenHalvesAndKernels() {
        var ingredients = createRecipeIngredientAnalyses(configuration, "80 g Walnusshälften", "20 g Walnusskerne");
        var steps = createRecipeInstructionAnalyzer(configuration).analyze(List.of("Walnüsse zerkleinern."), ingredients);
        assertThat(createRecipeIngredientAnalyzer(configuration).findIngredientsByUnmatched(ingredients, steps)).hasSize(2);
    }

    @Test
    void genericQuarkRefersToTheOnlyDeclaredLowFatQuark() {
        var ingredients = createRecipeIngredientAnalyses(configuration, "500 g Magerquark");
        var steps = createRecipeInstructionAnalyzer(configuration).analyze(List.of("Quark zugeben."), ingredients);
        assertThat(createRecipeIngredientAnalyzer(configuration).findIngredientsByUnmatched(ingredients, steps)).isEmpty();
    }

    @Test
    void genericQuarkDoesNotChooseBetweenDifferentQuarks() {
        var ingredients = createRecipeIngredientAnalyses(configuration, "500 g Magerquark", "200 g Vanillequark");
        var steps = createRecipeInstructionAnalyzer(configuration).analyze(List.of("Quark zugeben."), ingredients);
        assertThat(createRecipeIngredientAnalyzer(configuration).findIngredientsByUnmatched(ingredients, steps)).hasSize(2);
    }

    @Test
    void repeatedGenericOilStepsUseRepeatedOilIngredientsInOrder() {
        var ingredients = createRecipeIngredientAnalyses(configuration, "1 TL Öl", "60 g Olivenöl");
        var steps = createRecipeInstructionAnalyzer(configuration).analyze(List.of(
                "Mehl, Eier und Öl in den Mixtopf geben.",
                "Öl zugeben und dünsten."), ingredients);
        assertThat(createRecipeIngredientAnalyzer(configuration).findIngredientsByUnmatched(ingredients, steps)).isEmpty();
        assertThat(extractRecipeIngredientTermNotations(steps.get(0))).contains("Öl").doesNotContain("Olivenöl");
        assertThat(extractRecipeIngredientTermNotations(steps.get(1))).contains("Olivenöl").doesNotContain("Öl");
    }

    @Test
    void unequalOilAndGenericStepCountsRemainUnresolved() {
        var ingredients = createRecipeIngredientAnalyses(configuration, "1 TL Öl", "60 g Olivenöl");
        var steps = createRecipeInstructionAnalyzer(configuration).analyze(List.of("Öl zugeben."), ingredients);
        assertThat(createRecipeIngredientAnalyzer(configuration).findIngredientsByUnmatched(ingredients, steps))
                .extracting(ingredient -> ingredient.getIngredientNotation())
                .contains("Olivenöl");
    }

    @Test
    void genericChiliRefersToTheOnlyDeclaredRedChiliPepper() {
        var ingredients = createRecipeIngredientAnalyses(configuration, "1 rote Chilischote, frisch");
        var steps = createRecipeInstructionAnalyzer(configuration).analyze(List.of("Chili zugeben."), ingredients);
        assertThat(createRecipeIngredientAnalyzer(configuration).findIngredientsByUnmatched(ingredients, steps)).isEmpty();
    }

    @Test
    void genericChiliDoesNotChooseWhenAnotherChiliProductIsDeclared() {
        var ingredients = createRecipeIngredientAnalyses(configuration, "1 rote Chilischote", "100 g Sweet-Chili-Sauce");
        var steps = createRecipeInstructionAnalyzer(configuration).analyze(List.of("Chili zugeben."), ingredients);
        assertThat(createRecipeIngredientAnalyzer(configuration).findIngredientsByUnmatched(ingredients, steps)).hasSize(2);
    }

    @Test
    void genericVinegarRefersToTheOnlyDeclaredWhiteWineVinegar() {
        var ingredients = createRecipeIngredientAnalyses(configuration, "60 g Weißweinessig");
        var steps = createRecipeInstructionAnalyzer(configuration).analyze(List.of("Essig zugeben."), ingredients);
        assertThat(createRecipeIngredientAnalyzer(configuration).findIngredientsByUnmatched(ingredients, steps)).isEmpty();
    }

    @Test
    void genericVinegarDoesNotChooseBetweenDifferentVinegars() {
        var ingredients = createRecipeIngredientAnalyses(configuration, "60 g Weißweinessig", "20 g Apfelessig");
        var steps = createRecipeInstructionAnalyzer(configuration).analyze(List.of("Essig zugeben."), ingredients);
        assertThat(createRecipeIngredientAnalyzer(configuration).findIngredientsByUnmatched(ingredients, steps)).hasSize(2);
    }

    @Test
    void commonSpecificIngredientsUseTheirUnambiguousGenericNames() {
        Map.ofEntries(
                        Map.entry("150 g Knollensellerie", "Sellerie zugeben."),
                        Map.entry("700 g Weizenmehl Type 550", "Mehl zugeben."),
                        Map.entry("100 g Blattspinat", "Spinat zugeben."),
                        Map.entry("100 g Babyspinat", "Spinat zugeben."),
                        Map.entry("30 g Apfelessig", "Essig zugeben."),
                        Map.entry("100 g Feinkristallzucker", "Zucker zugeben."),
                        Map.entry("2 TL Weinstein-Backpulver", "Backpulver zugeben."),
                        Map.entry("2 Prisen Muskatnuss", "Muskat zugeben."),
                        Map.entry("150 g Cherry-Tomaten", "Tomaten zugeben."),
                        Map.entry("40 g Speisestärke", "Stärke zugeben."),
                        Map.entry("200 g Brokkoliröschen", "Brokkoli zugeben."),
                        Map.entry("10 Basilikumblätter", "Basilikum zugeben."),
                        Map.entry("1 TL Kreuzkümmelsamen", "Kreuzkümmel zugeben."),
                        Map.entry("250 g Rinderhackfleisch", "Hackfleisch zugeben."),
                        Map.entry("250 g Lachsfilet", "Lachs zugeben."),
                        Map.entry("30 g Pflanzenöl", "Öl zugeben."),
                        Map.entry("500 g Hokkaido-Kürbis", "Kürbis zugeben."),
                        Map.entry("1 Chilischote", "Chili zugeben."),
                        Map.entry("20 g Maisstärke", "Stärke zugeben."),
                        Map.entry("500 g Vollmilch", "Milch zugeben."),
                        Map.entry("1 EL Kakaopulver", "Kakao zugeben."),
                        Map.entry("30 g Hartweizengrieß", "Grieß zugeben."),
                        Map.entry("500 g Hähnchenbrustfilet", "Hähnchenbrust zugeben."),
                        Map.entry("500 g Hähnchenbrustfilets", "Hähnchenbrust zugeben."),
                        Map.entry("1 Salatgurke", "Gurke zugeben."),
                        Map.entry("100 g Staudensellerie", "Sellerie zugeben."),
                        Map.entry("200 g Doppelrahm-Frischkäse", "Frischkäse zugeben."),
                        Map.entry("1 TL Meersalz", "Salz zugeben."),
                        Map.entry("250 g Basmati-Reis", "Reis zugeben."),
                        Map.entry("250 g Magertopfen", "Topfen zugeben."),
                        Map.entry("250 g Weissmehl", "Mehl zugeben."),
                        Map.entry("4 Kardamomkapseln", "Kardamom zugeben."),
                        Map.entry("1 TL Korianderkörner", "Koriander zugeben."),
                        Map.entry("350 g Blumenkohlröschen", "Blumenkohl zugeben."),
                        Map.entry("2 TL Dijon-Senf", "Senf zugeben."),
                        Map.entry("100 g Bärlauchblätter", "Bärlauch zugeben."),
                        Map.entry("1 EL Paprika edelsüß", "Paprikapulver zugeben."),
                        Map.entry("1 Würfel Gemüsebrühe", "Brühwürfel zugeben."),
                        Map.entry("Wasser, zum Kochen", "Salzwasser zum Kochen bringen."))
                .forEach((ingredient, instruction) -> {
                    var ingredients = createRecipeIngredientAnalyses(configuration, ingredient);
                    var steps = createRecipeInstructionAnalyzer(configuration).analyze(List.of(instruction), ingredients);
                    assertThat(createRecipeIngredientAnalyzer(configuration).findIngredientsByUnmatched(ingredients, steps))
                            .as("generic reference for %s", ingredient)
                            .isEmpty();
                });
    }

    @Test
    void sharedGenericProduceNameDoesNotChooseBetweenSpecificVarieties() {
        var spinachIngredients = createRecipeIngredientAnalyses(configuration, "100 g Blattspinat", "100 g Babyspinat");
        var spinachSteps = createRecipeInstructionAnalyzer(configuration).analyze(List.of("Spinat zugeben."), spinachIngredients);
        assertThat(createRecipeIngredientAnalyzer(configuration).findIngredientsByUnmatched(spinachIngredients, spinachSteps)).hasSize(2);

        var tomatoIngredients = createRecipeIngredientAnalyses(configuration, "100 g Cherry-Tomaten", "1 Tomate");
        var tomatoSteps = createRecipeInstructionAnalyzer(configuration).analyze(List.of("Tomaten zugeben."), tomatoIngredients);
        assertThat(createRecipeIngredientAnalyzer(configuration).findIngredientsByUnmatched(tomatoIngredients, tomatoSteps))
                .extracting(ingredient -> ingredient.getIngredientNotation())
                .containsExactly("Cherry-Tomaten");
    }

    @Test
    void genericPaprikaPowderDoesNotChooseBetweenSweetAndHotVarieties() {
        var ingredients = createRecipeIngredientAnalyses(configuration,
                "1 TL Paprika edelsüß", "1 TL Paprika rosenscharf");
        var steps = createRecipeInstructionAnalyzer(configuration).analyze(List.of("Paprikapulver zugeben."), ingredients);

        assertThat(createRecipeIngredientAnalyzer(configuration).findIngredientsByUnmatched(ingredients, steps)).hasSize(2);
    }

    @Test
    void coloredPeppersMatchTheirCutFormNames() {
        Map.of(
                        "200 g rote Paprika", "Paprikastücke zugeben.",
                        "200 g gelbe Paprika", "Paprikawürfel zugeben.",
                        "200 g grüne Paprika", "Paprikastreifen zugeben.")
                .forEach((ingredient, instruction) -> {
                    var ingredients = createRecipeIngredientAnalyses(configuration, ingredient);
                    var steps = createRecipeInstructionAnalyzer(configuration).analyze(List.of(instruction), ingredients);
                    assertThat(createRecipeIngredientAnalyzer(configuration).findIngredientsByUnmatched(ingredients, steps)).isEmpty();
                });
    }

    @Test
    void oneCutPepperStepUsesAllDeclaredColors() {
        var ingredients = createRecipeIngredientAnalyses(configuration,
                "200 g rote Paprika", "200 g gelbe Paprika", "200 g grüne Paprika");
        var steps = createRecipeInstructionAnalyzer(configuration).analyze(
                List.of("Paprikastücke in den Mixtopf geben."), ingredients);

        assertThat(createRecipeIngredientAnalyzer(configuration).findIngredientsByUnmatched(ingredients, steps)).isEmpty();
    }

    @Test
    void plainPaprikaSelectsAColoredPepperWhenNoPowderIsDeclared() {
        var ingredients = createRecipeIngredientAnalyses(configuration, "200 g rote Paprika");
        var steps = createRecipeInstructionAnalyzer(configuration).analyze(List.of("Paprika zugeben."), ingredients);

        assertThat(createRecipeIngredientAnalyzer(configuration).findIngredientsByUnmatched(ingredients, steps)).isEmpty();
    }

    @Test
    void plainPaprikaSelectsPowderInsteadOfAColoredPepperWhenBothAreDeclared() {
        var ingredients = createRecipeIngredientAnalyses(configuration,
                "200 g rote Paprika", "1 TL Paprika edelsüß");
        var steps = createRecipeInstructionAnalyzer(configuration).analyze(List.of("Paprika zugeben."), ingredients);

        assertThat(createRecipeIngredientAnalyzer(configuration).findIngredientsByUnmatched(ingredients, steps))
                .extracting(ingredient -> ingredient.getIngredientNotation())
                .containsExactly("rote Paprika");
    }
}
