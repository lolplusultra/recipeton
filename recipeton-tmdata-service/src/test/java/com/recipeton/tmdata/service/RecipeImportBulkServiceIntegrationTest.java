package com.recipeton.tmdata.service;

/* Derived test harness: Copyright (C) 2021 tincomisc; modified 2026 Recipeton contributors.
 * SPDX-License-Identifier: GPL-3.0-or-later
 * The upstream fixture is replaced with original examples and the contributed water photo.
 */
import com.recipeton.tmdata.service.recipe.RecipeImportBulkService;
import com.recipeton.tmdata.service.recipe.RecipeRepository;
import com.recipeton.tmdata.test.support.AbstractIntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import static org.assertj.core.api.Assertions.assertThat;

public class RecipeImportBulkServiceIntegrationTest extends AbstractIntegrationTest {
    @Autowired private RecipeImportBulkService imports;
    @Autowired private RecipeRepository recipes;
    @Autowired private JdbcTemplate jdbc;

    @Test void importsOriginalExamplesWithTheirContributedPhoto() throws Exception {
        Path folder = applicationConfiguration.getBookRecipesImportPath();
        Files.createDirectories(folder);
        for (String uid : List.of("warmwasser", "parserlabor")) {
            try (var source = getClass().getResourceAsStream("/examples/de/" + uid + ".yaml")) {
                assertThat(source).as("committed example %s", uid).isNotNull();
                Files.copy(source, folder.resolve(uid + ".yaml"));
            }
            if (uid.equals("warmwasser")) {
                try (var photo = getClass().getResourceAsStream("/examples/de/warmwasser.jpg")) {
                    assertThat(photo).as("included example photo").isNotNull();
                    Files.copy(photo, folder.resolve(uid + ".jpg"));
                }
                var image = ImageIO.read(folder.resolve(uid + ".jpg").toFile());
                assertThat(image).isNotNull();
                assertThat(image.getWidth()).isEqualTo(image.getHeight()).isGreaterThanOrEqualTo(480);
            } else {
                ImageIO.write(new BufferedImage(480, 230, BufferedImage.TYPE_INT_RGB), "jpg", folder.resolve(uid + ".jpg").toFile());
            }
        }
        imports.doImport();
        for (String uid : List.of("warmwasser", "parserlabor")) {
            assertThat(recipes.findFirstByUid(uid)).as(uid).isPresent();
            assertThat(applicationConfiguration.getBookRecipesImportCompletePath().resolve(uid + ".yaml")).exists();
            assertThat(applicationConfiguration.getBookAssetsPath().resolve(uid + ".jpg")).exists();
        }
        // Check real generated SQLite values, not just successful file moves.
        String query = """
                SELECT r.uid, tr.time, temp.value, speed.value, direction.value, program.program,
                       turboType.value, turbo.impulseCount
                FROM guidedTmSettingStep g
                JOIN recipeStep rs ON rs.id=g.recipeStep_id
                JOIN recipe r ON r.id=rs.recipe_id
                JOIN tmControl t ON t.id=g.tmControl_id
                JOIN tmControlTemperatureType temp ON temp.id=t.tmControlTemperatureType_id
                LEFT JOIN tmControlTimeRange tr ON tr.tmControl_id=t.id AND tr.rangeType_id=1
                LEFT JOIN tmControlSpeed ts ON ts.id=t.id
                LEFT JOIN tmControlRotationDirectionType direction ON direction.id=ts.tmControlRotationDirectionType_id
                LEFT JOIN tmControlSpeedRange sr ON sr.tmControlSpeed_id=ts.id AND sr.rangeType_id=1
                LEFT JOIN tmControlSpeedType speed ON speed.id=sr.tmControlSpeedType_id
                LEFT JOIN tmControlProgram tp ON tp.id=t.id
                LEFT JOIN tmControlProgramType program ON program.id=tp.tmControlProgramType_id
                LEFT JOIN tmControlProgramTurbo turbo ON turbo.tmControl_id=t.id
                LEFT JOIN tmControlTurboType turboType ON turboType.id=turbo.tmControlTurboType_id
                WHERE r.uid IN ('warmwasser', 'parserlabor')
                """;
        var commands = jdbc.query(query, (rs, row) -> {
            var speed = rs.getBigDecimal(4);
            return rs.getString(1) + ":" + rs.getString(2) + ":" + rs.getInt(3) + ":" +
                    (speed == null ? null : speed.stripTrailingZeros().toPlainString()) + ":" +
                    rs.getString(5) + ":" + rs.getString(6) + ":" + rs.getString(7) + ":" + rs.getString(8);
        });
        assertThat(commands).containsExactlyInAnyOrder(
                "warmwasser:10:0:1:clockwise:null:null:null",
                "warmwasser:10:0:0.5:counterclockwise:null:null:null",
                "warmwasser:300:37:1:clockwise:null:null:null",
                "warmwasser:10:0:0.3:clockwise:null:null:null",
                "parserlabor:10:0:1:clockwise:null:null:null",
                "parserlabor:10:0:0.5:counterclockwise:null:null:null",
                "parserlabor:10:0:0.3:clockwise:null:null:null",
                "parserlabor:2:0:null:null:dough:null:null",
                "parserlabor:null:0:null:null:turbo:1000:1",
                "parserlabor:62:37:1:clockwise:null:null:null",
                "parserlabor:3723:0:1:clockwise:null:null:null",
                "parserlabor:1:121:1:clockwise:null:null:null");
    }
}
