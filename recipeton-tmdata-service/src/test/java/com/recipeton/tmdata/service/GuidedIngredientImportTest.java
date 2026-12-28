package com.recipeton.tmdata.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.recipeton.tmdata.service.recipe.RecipeImportService;
import com.recipeton.tmdata.test.support.AbstractIntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** Original synthetic fixtures exercise the persisted guided steps, without device access. */
class GuidedIngredientImportTest extends AbstractIntegrationTest {
    @Autowired private RecipeImportService imports;
    @Autowired private JdbcTemplate jdbc;

    @Test
    void shortOilAliasesAndBasketWeighingProduceOneOilStepAndAWorkingRiceScale() throws Exception {
        Path folder = Files.createDirectories(testRootPath.resolve("guided-ingredient-inputs"));
        // Separate sentences and both comma/"und" joined instructions use the same path.
        List<List<String>> variants = List.of(
                List.of("Wasser, Salz und Öl in den Mixtopf geben.", "Gareinsatz einhängen.",
                        "Reis einwiegen.", "[10 Sek./Stufe 1] vermischen.", "Reis auf einen Teller geben."),
                List.of("Wasser, Salz und Öl in den Mixtopf geben, Gareinsatz einhängen, Reis einwiegen "
                        + "und [10 Sek./Stufe 1] vermischen. Reis auf einen Teller geben."),
                List.of("Wasser, Salz und Öl in den Mixtopf geben, Gareinsatz einhängen, Reis einwiegen, "
                        + "mit dem Spatel vermischen und [10 Sek./Stufe 1] vermischen. Reis auf einen Teller geben."));

        for (int variant = 0; variant < variants.size(); variant++) {
            String uid = "guided-ingredient-" + variant;
            Path source = folder.resolve(uid + ".yaml");
            new ObjectMapper().writeValue(source.toFile(), Map.of(
                    "name", "Waagen-Test " + variant,
                    "recipeYield", "2 Portionen", "recipeCategory", List.of("Grundrezepte"),
                    "devices", List.of("TM5"), "locale", "de-DE", "source", "local",
                    "recipeSections", List.of(Map.of("name", "Prüfung",
                            "ingredients", List.of("800 g Wasser", "1 TL Salz", "15 g Olivenöl (optional)",
                                    "60 - 280 g Langkornreis"),
                            "instructions", variants.get(variant)))));
            Path picture = folder.resolve(uid + ".jpg");
            ImageIO.write(new BufferedImage(480, 230, BufferedImage.TYPE_INT_RGB), "jpg", picture.toFile());
            Long recipeId = imports.doImportRecipe(source, picture).getRight();
            assertThat(recipeId).isNotNull();

            String steps = " FROM recipeStep s JOIN guidedStep g ON g.recipeStep_id=s.id ";
            assertThat(jdbc.queryForObject("SELECT count(*)" + steps
                    + "JOIN guidedCreatedIngredientStep c ON c.guidedStep_id=g.id WHERE s.recipe_id=?",
                    Integer.class, recipeId)).as("no duplicate invented ingredients: %s", uid).isZero();
            assertThat(jdbc.queryForObject("SELECT count(*)" + steps
                    + "JOIN guidedIngredientStepIngredient i ON i.guidedIngredientStep_id=g.id WHERE s.recipe_id=?",
                    Integer.class, recipeId)).as("water, salt, oil and rice: %s", uid).isEqualTo(4);

            var weighing = jdbc.queryForList("""
                    SELECT i.guidedIngredientStepWeighingAttribute_id AS scale,
                           l.text AS instruction, amount.amount AS amount, amount.rangeType_id AS rangeType
                    FROM recipeStep s JOIN guidedStep g ON g.recipeStep_id=s.id
                    JOIN guidedIngredientStepIngredient i ON i.guidedIngredientStep_id=g.id
                    JOIN guidedIngredientStepTextLang l ON l.guidedIngredientStepText_id=i.guidedIngredientStepText_id
                    JOIN guidedIngredientStepIngredientAmountRange amount
                      ON amount.guidedIngredientStep_id=i.guidedIngredientStep_id
                      AND amount.recipeStep_id=i.recipeStep_id AND amount.recipeIngredient_id=i.recipeIngredient_id
                    WHERE s.recipe_id=? AND l.text='Reis einwiegen'
                    ORDER BY amount.rangeType_id
                    """, recipeId);
            assertThat(weighing).as("real weighing step, with the original amount range: %s", uid).hasSize(2);
            assertThat(weighing).allSatisfy(row -> assertThat(((Number) row.get("scale")).intValue()).isEqualTo(1));
            assertThat(((Number) weighing.get(0).get("amount")).doubleValue()).isEqualTo(60);
            assertThat(((Number) weighing.get(1).get("amount")).doubleValue()).isEqualTo(280);
        }
        assertThat(jdbc.queryForList("PRAGMA foreign_key_check")).isEmpty();
        assertThat(jdbc.queryForObject("PRAGMA integrity_check", String.class)).isEqualTo("ok");
    }
}
