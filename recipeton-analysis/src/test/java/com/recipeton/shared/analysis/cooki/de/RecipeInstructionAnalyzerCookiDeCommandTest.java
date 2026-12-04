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
import com.recipeton.shared.analysis.domain.RecipeCommandRotation;
import com.recipeton.shared.analysis.test.support.RecipetonAnalyzerTestAssertTrait;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class RecipeInstructionAnalyzerCookiDeCommandTest implements RecipetonAnalyzerTestAssertTrait {

    private final RecipeAnalyzerConfiguration configuration = new RecipeAnalyzerCookiDeConfiguration();

    @Test void manualTextAndFullWidthBracketsNeverBecomeCommands() {
        assertThat(createRecipeInstructionAnalyzer(configuration).analyze(List.of(
                "Zutaten 3 Sekunden Stufe 5 zerkleinern.",
                "Mischen: ［3 Sek./Stufe 5］."
        ), createRecipeIngredientAnalyses(configuration)))
                .allSatisfy(step -> assertThat(step.getCommandTerms()).isEmpty());
    }

    @Test
    public void testAcceptGivenInstructionWithDurationHalfSecondsThenTermsContainsDuration() {
        assertThatRecipeCommandTermWrapping("0.5 Sek.", configuration).satisfies(t -> assertThat(t.getDuration()).isEqualTo(Duration.ofMillis(500)));
    }

    @Test
    public void testAcceptGivenInstructionWithDurationHoursThenTermsContainsDuration() {
        assertThatRecipeCommandTermWrapping("5 Std.", configuration).satisfies(t -> assertThat(t.getDuration()).isEqualTo(Duration.ofHours(5)));
    }

    @Test
    public void testAcceptGivenInstructionWithDurationMinutesThenTermsContainsDuration() {
        assertThatRecipeCommandTermWrapping("5 Min.", configuration).satisfies(t -> assertThat(t.getDuration()).isEqualTo(Duration.ofMinutes(5)));
    }

    @Test
    public void testAcceptGivenInstructionWithDurationSecondsThenTermsContainsDuration() {
        assertThatRecipeCommandTermWrapping("5 Sek.", configuration).satisfies(t -> assertThat(t.getDuration()).isEqualTo(Duration.ofSeconds(5)));
    }

    @Test
    public void testAcceptGivenInstructionWithNoRecognizedContentThenTermsEmpty() {
        assertThat(createRecipeInstructionAnalyzer(configuration).analyze(List.of(createWrappedCommand("otherjunk", configuration)), createRecipeIngredientAnalyses(configuration)))
                .singleElement()
                .satisfies(ria -> assertThat(ria.getCommandTerms()).isEmpty());
    }

    @Test
    public void testAcceptGivenInstructionWithSpeedSlowThenTermsContainsSpeed() {
        assertThatRecipeCommandTermWrapping("stuffe \uE002", configuration).satisfies(t -> assertThat(t.getSpeed()).isEqualTo(new BigDecimal("0.3")));
    }

    @Test
    public void testAcceptGivenInstructionWithSpeedThenTermsContainsSpeed() {
        assertThatRecipeCommandTermWrapping("stuffe 1", configuration).satisfies(t -> assertThat(t.getSpeed()).isEqualTo(new BigDecimal("1")));
    }

    @Test
    public void standardGermanCommandPreservesAllCookingSettings() {
        assertThatRecipeCommandTermWrapping("10 Min./120°C/Linkslauf/Stufe 1", configuration).satisfies(command -> {
            assertThat(command.getDuration()).isEqualTo(Duration.ofMinutes(10));
            assertThat(command.getTemperature()).isEqualTo(120L);
            assertThat(command.getRotation()).isEqualTo(RecipeCommandRotation.REVERSE);
            assertThat(command.getSpeed()).isEqualByComparingTo("1");
        });
    }

    @Test
    public void germanDecimalCommaAndSpacingAreAccepted() {
        assertThatRecipeCommandTermWrapping("5 Sek/100 °C/Stufe 0,5", configuration).satisfies(command -> {
            assertThat(command.getDuration()).isEqualTo(Duration.ofSeconds(5));
            assertThat(command.getTemperature()).isEqualTo(100L);
            assertThat(command.getSpeed()).isEqualByComparingTo("0.5");
        });
    }

    @Test
    public void combinedGermanTimeUnitsAreAddedWithoutLosingSeconds() {
        assertThatRecipeCommandTermWrapping("3 Min. 30 Sek./Stufe 4", configuration)
                .satisfies(command -> assertThat(command.getDuration()).isEqualTo(Duration.ofSeconds(210)));
        assertThatRecipeCommandTermWrapping("1 Std. 2 Min. 3 Sek./Stufe 1", configuration)
                .satisfies(command -> assertThat(command.getDuration()).isEqualTo(Duration.ofSeconds(3723)));
    }

    @Test
    public void correctlySpelledSlowSpeedIsRecognized() {
        assertThatRecipeCommandTermWrapping("Stufe \uE002", configuration)
                .satisfies(command -> assertThat(command.getSpeed()).isEqualByComparingTo("0.3"));
        assertThatRecipeCommandTermWrapping("Sanftrührstufe", configuration)
                .satisfies(command -> assertThat(command.getSpeed()).isEqualByComparingTo("0.3"));
    }
}
