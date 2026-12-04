package com.recipeton.tmdata.service;

/* Derived test harness: Copyright (C) 2021 tincomisc; modified 2026 Recipeton contributors.
 * SPDX-License-Identifier: GPL-3.0-or-later
 * The upstream recipe/photo fixture is deliberately replaced with synthetic data.
 */
import com.recipeton.tmdata.service.recipe.RecipeImportBulkService;
import com.recipeton.tmdata.service.recipe.RecipeRepository;
import com.recipeton.tmdata.test.support.AbstractIntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import static org.assertj.core.api.Assertions.assertThat;

public class RecipeImportBulkServiceIntegrationTest extends AbstractIntegrationTest {
    @Autowired private RecipeImportBulkService imports;
    @Autowired private RecipeRepository recipes;

    @Test void importsSyntheticRecipeWithoutThirdPartyRecipeOrPhoto() throws Exception {
        Path folder = applicationConfiguration.getBookRecipesImportPath();
        Files.createDirectories(folder);
        Files.writeString(folder.resolve("synthetic.yaml"), "{\"name\":\"Synthetischer Wassertest\",\"locale\":\"de-DE\",\"source\":\"local\",\"devices\":[\"TM5\"],\"recipeYield\":\"2 Portionen\",\"difficulty\":\"einfach\",\"totalTime\":\"PT10S\",\"recipeSections\":[{\"name\":\"Test\",\"ingredients\":[\"100 g Wasser\"],\"instructions\":[\"Wasser in den Mixtopf geben. [10 Sek./Stufe 1] rühren.\"]}]}");
        ImageIO.write(new BufferedImage(480, 230, BufferedImage.TYPE_INT_RGB), "jpg", folder.resolve("synthetic.jpg").toFile());
        imports.doImport();
        assertThat(recipes.findFirstByUid("synthetic")).isPresent();
        assertThat(applicationConfiguration.getBookRecipesImportCompletePath().resolve("synthetic.yaml")).exists();
        assertThat(applicationConfiguration.getBookAssetsPath().resolve("synthetic.jpg")).exists();
    }
}
