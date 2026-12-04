package com.recipeton.shared.analysis.cooki.de;

/*-
 * #%L
 * recipeton-shared
 * %%
 * Copyright (C) 2021 tincomisc
 * %%
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as
 * published by the Free Software Foundation, either version 3 of the
 * License, or (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public
 * License along with this program.  If not, see
 * <http://www.gnu.org/licenses/gpl-3.0.html>.
 * #L%
 */

import com.recipeton.shared.analysis.configuration.RecipeAnalyzerConfiguration;
import com.recipeton.shared.analysis.configuration.cooki.RecipeAnalyzerCookiDeConfiguration;
import com.recipeton.shared.analysis.service.RecipeIngredientAnalyzer;
import com.recipeton.shared.analysis.test.support.RecipetonAnalyzerTestFixtureTrait;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static com.recipeton.shared.analysis.configuration.cooki.RecipeAnalyzerCookiDeConfiguration.*;
import static org.assertj.core.api.Assertions.assertThat;

// WIP!
public class RecipeIngredientAnalyzerCookiDeTest implements RecipetonAnalyzerTestFixtureTrait {

    private final RecipeAnalyzerConfiguration configuration = new RecipeAnalyzerCookiDeConfiguration();
    private final RecipeIngredientAnalyzer analyzer = createRecipeIngredientAnalyzer(configuration);

    @Test
    void testAnalyzeGivenIngredientWithMagnitudAndNameThenReturnsRecipeIngredient1() {
        String text = "2 Prisen Pfeffer, frisch gemahlen";
        assertThat(analyzer.analyze(text))
                .isEqualTo(
                        createRecipeIngredientAnalysis(text, "Pfeffer", configuration)
                                .setMagnitudeFromValue(new BigDecimal(2))
                                .setMagnitudeFrom("2")
                                .setUnit(createMeasurementUnitAnalysis("Prisen", UNIT_PINCH_DE))
                                .setPreparation("frisch gemahlen")
                                .setOptional(false));
    }

    @Test
    void testAnalyzeGivenIngredientWithMagnitudAndNameThenReturnsRecipeIngredient2() {
        String text = "1 Granatapfel, Kerne herausgelöst (ca. 100 g)";
        assertThat(analyzer.analyze(text))
                .isEqualTo(
                        createRecipeIngredientAnalysis(text, "Granatapfel", configuration)
                                .setMagnitudeFromValue(BigDecimal.ONE)
                                .setMagnitudeFrom("1")
                                .setUnit(createMeasurementUnitAnalysis(UNIT_PIECE_DE, true))
                                .setPreparation("Kerne herausgelöst (ca. 100 g)")
                                .setOptional(false));
    }

    @Test
    void testAnalyzeGivenIngredientWithMagnitudAndNameThenReturnsRecipeIngredient3() {
        String text = "5 Stängel frische Petersilie";
        assertThat(analyzer.analyze(text))
                .isEqualTo(
                        createRecipeIngredientAnalysis(text, "Petersilie", configuration)
                                .setMagnitudeFromValue(new BigDecimal(5))
                                .setMagnitudeFrom("5")
                                .setUnit(createMeasurementUnitAnalysis("Stängel", UNIT_PIECE_STANGEL))
                                .setPreparation("frische")
                                .setOptional(false));
    }

    @Test
    void packageAbbreviationIsParsedAsUnit() {
        var ingredient = analyzer.analyze("1 Pck. Trockenhefe");

        assertThat(ingredient.getIngredientNotation()).isEqualTo("Trockenhefe");
        assertThat(ingredient.getUnit().getText()).isEqualTo("Pck.");
    }

    @Test
    void knifeTipAbbreviationIsParsedAsUnit() {
        var ingredient = analyzer.analyze("1 Msp. Safranpulver");

        assertThat(ingredient.getIngredientNotation()).isEqualTo("Safranpulver");
        assertThat(ingredient.getUnit().getText()).isEqualTo("Msp.");
    }

    @Test
    void heapedQualifierDoesNotBecomeTheIngredientName() {
        var ingredient = analyzer.analyze("1 geh. TL Korianderkörner");

        assertThat(ingredient.getIngredientNotation()).isEqualTo("Korianderkörner");
        assertThat(ingredient.getUnit().getText()).isEqualTo("TL");
        assertThat(ingredient.getPreparation()).isEqualTo("geh.");
    }

    @Test
    void originalWaterDemoKeepsWaterNamesAndDifferentUnitsSeparate() {
        var water = analyzer.analyze("700 ml Wasser");
        assertThat(water.getMagnitudeFromValue()).isEqualByComparingTo("700");
        assertThat(water.getUnit().getText()).isEqualTo("ml");
        assertThat(water.getIngredientNotation()).isEqualTo("Wasser");
        var h2o = analyzer.analyze("300 g H2O");
        assertThat(h2o.getMagnitudeFromValue()).isEqualByComparingTo("300");
        assertThat(h2o.getUnit().getText()).isEqualTo("g");
        assertThat(h2o.getIngredientNotation()).isEqualTo("H2O");
    }

    @Test
    void parserLaboratoryUsesSupportedFractionsRangesAndAlternatives() {
        var half = analyzer.analyze("½ TL Unsichtbarkeitspulver");
        assertThat(half.getMagnitudeFromValue()).isEqualByComparingTo("0.5");
        assertThat(half.getUnit().getText()).isEqualTo("TL");
        assertThat(half.getIngredientNotation()).isEqualTo("Unsichtbarkeitspulver");
        var range = analyzer.analyze("1 - 2 Prisen Geduld");
        assertThat(range.getMagnitudeFromValue()).isEqualByComparingTo("1");
        assertThat(range.getMagnitudeToValue()).isEqualByComparingTo("2");
        assertThat(range.getIngredientNotation()).isEqualTo("Geduld");
        var alternative = analyzer.analyze("10 g Zauberzucker oder Wunschsalz");
        assertThat(alternative.getIngredientNotation()).isEqualTo("Zauberzucker");
        assertThat(alternative.getAlternative().getIngredientNotation()).isEqualTo("Wunschsalz");
        var optional = analyzer.analyze("1 TL Einbildung (optional)");
        assertThat(optional.getPreparation()).contains("optional");
        assertThat(optional.isOptional()).as("optional text currently needs manual review").isFalse();
    }
}
