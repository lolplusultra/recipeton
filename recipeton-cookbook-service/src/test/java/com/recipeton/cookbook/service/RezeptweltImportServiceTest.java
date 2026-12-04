package com.recipeton.cookbook.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.recipeton.cookbook.config.ApplicationConfiguration;
import com.recipeton.shared.domain.RecipeDefinition;
import com.recipeton.shared.util.ObjectMapperFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.web.server.ResponseStatusException;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.URI;
import java.nio.file.*;
import java.util.Map;
import java.util.Arrays;
import java.util.Collections;

import static org.assertj.core.api.Assertions.*;

class RezeptweltImportServiceTest {
    static final String URL = "https://www.rezeptwelt.de/saucendipsbrotaufstriche-rezepte/allround-grillmarinade-grillsauce-fuer-schwein-rind-und-huhn/x3ukhns9-f519c-380564-cfcd2-u7l1kv2y";
    static final String FIXTURE = "<div itemscope itemtype='https://schema.org/Recipe'>" +
            "<meta itemprop='name' content='Synthetische Testsauce'><meta itemprop='totalTime' content='PT2M'>" +
            "<span itemprop='recipeYield'>2</span><p>Zutaten</p><ul><li itemprop='recipeIngredient'><span>10</span><span> g</span> Salz</li></ul>" +
            "<section itemprop='recipeInstructions'><h5 itemprop='name'>Zubereitung</h5>" +
            "<div itemprop='itemListElement'><span itemprop='text'>Mischen. <img alt='Linkslauf' src='x'> [3 Sek./Stufe 5] <script>evil()</script></span></div></section></div>" +
            "<meta property='og:image' content='https://d1a52lafkyga3q.cloudfront.net/recipeimage/test.jpg'>" +
            "<script>window.recipeDetail = {\"tm_version\":\"TM31\"}</script>";
    @TempDir Path root;

    @Test void parsesMicrodataAndPreservesManualModelWithoutExecutableCommands() throws Exception {
        RezeptweltImportService.Parsed parsed = RezeptweltImportService.parse(FIXTURE, URI.create(URL));
        assertThat(parsed.definition.getDevices()).containsExactly("TM31");
        assertThat(parsed.definition.getRecipeSections().get(0).getIngredients()).containsExactly("10 g Salz");
        assertThat(parsed.definition.getRecipeSections().get(1).getInstructions().get(0))
                .contains("Linkslauf", "［3 Sek./Stufe 5］").doesNotContain("[", "]", "evil()", "<");
        assertThat(parsed.definition.getSource()).isEqualTo(URL);
        assertThat(parsed.definition.getHints()).anyMatch(h -> h.contains("ohne KI"));
    }

    @Test void validatesRecipeAndImageHostsPortsSchemesAndPrivateAddresses() throws Exception {
        for (String bad : new String[]{"http://www.rezeptwelt.de/a", "https://localhost/a", "https://www.rezeptwelt.de.evil.test/a", "https://www.rezeptwelt.de@127.0.0.1/a", "file:///etc/passwd", URL.replace(".de/", ".de:8443/"), "https://www.rezeptwelt.de/suche"})
            assertThatThrownBy(() -> RezeptweltImportService.recipeUri(bad)).isInstanceOf(ResponseStatusException.class);
        for (String bad : new String[]{"https://other.cloudfront.net/image.jpg", "https://127.0.0.1/x", "http://d1a52lafkyga3q.cloudfront.net/x"})
            assertThatThrownBy(() -> RezeptweltImportService.checkUri(URI.create(bad), true)).isInstanceOf(IllegalArgumentException.class);
        for (String address : new String[]{"127.0.0.1", "192.168.178.1", "169.254.1.1", "::1", "fc00::1", "100.64.0.1"})
            assertThatThrownBy(() -> RezeptweltImportService.checkPublicAddress(InetAddress.getByName(address))).isInstanceOf(IOException.class);
        assertThat(RezeptweltImportService.identifier(RezeptweltImportService.recipeUri(URL + "?tracking=x#top")))
                .isEqualTo(RezeptweltImportService.identifier(URI.create(URL)));
    }

    private String nestedStepFixture(boolean sectionHeading) {
        return FIXTURE.replace("<h5 itemprop='name'>Zubereitung</h5>", sectionHeading ? "<h5 itemprop='name'>Sauce</h5>" : "")
                .replace("<div itemprop='itemListElement'>", "<div itemprop='itemListElement' itemscope itemtype='https://schema.org/HowToStep'><meta itemprop='name' content='Das Test...'>")
                .replace("<span itemprop='text'>Mischen. <img alt='Linkslauf' src='x'> [3 Sek./Stufe 5] <script>evil()</script></span>",
                        "<div itemprop='text'><p>Das Testgemüse marinieren.</p><p>Mit <img alt='Linkslauf' src='x'><b class='d-none'>\"Linkslauf\"</b> mischen.<br><br>[3 Sek./Stufe 5] <script>evil()</script></p></div>");
    }

    @Test void stepMetadataIsNotASectionHeadingAndParagraphsAndSymbolsArePreserved() throws Exception {
        RecipeDefinition parsed = RezeptweltImportService.parse(nestedStepFixture(false), URI.create(URL)).definition;
        assertThat(parsed.getRecipeSections().get(1).getName()).isEmpty();
        assertThat(parsed.getRecipeSections().get(1).getInstructions()).containsExactly(
                "Das Testgemüse marinieren.\n\nMit Linkslauf mischen.\n\n［3 Sek./Stufe 5］");
        assertThat(parsed.getDocumentVersion()).isEqualTo("rezeptwelt-2");
        assertThat(RezeptweltImportService.parse(nestedStepFixture(true), URI.create(URL)).definition
                .getRecipeSections().get(1).getName()).isEqualTo("Sauce");
    }

    @Test void untouchedLegacySourceIsReinterpretedWithoutNetworkOrFileWritesButCustomEditsArePreserved() throws Exception {
        String html = FIXTURE.replace("<h5 itemprop='name'>Zubereitung</h5>", "")
                .replace("<div itemprop='itemListElement'>", "<div itemprop='itemListElement' itemscope><meta itemprop='name' content='Das Test...'>")
                .replace("Mischen. <img alt='Linkslauf' src='x'> [3 Sek./Stufe 5] <script>evil()</script>", "Das Testgemüse marinieren.<br><br>Danach mischen.");
        RecipeDefinition stored = RezeptweltImportService.parse(html, URI.create(URL)).definition;
        stored.setDocumentVersion(null);
        stored.getRecipeSections().get(1).setName("Das Test...").setInstructions(Collections.singletonList("Das Testgemüse marinieren. Danach mischen."));
        Path book = Files.createDirectories(root.resolve(RezeptweltImportService.BOOK));
        String id = RezeptweltImportService.identifier(URI.create(URL));
        Path archive = Files.createDirectories(book.resolve(".sources").resolve(id)).resolve("source.html");
        Files.writeString(archive, html);
        Path source = Files.createDirectories(book.resolve("recipe")).resolve(id + ".yaml");
        new ObjectMapperFactory().createInstance(false).writeValue(source.toFile(), stored);
        byte[] before = Files.readAllBytes(source), archived = Files.readAllBytes(archive);
        RecipeDefinition corrected = RezeptweltImportService.restoreArchivedStructure(source, stored);
        assertThat(corrected.getRecipeSections().get(1).getName()).isEmpty();
        assertThat(corrected.getRecipeSections().get(1).getInstructions()).containsExactly("Das Testgemüse marinieren.\n\nDanach mischen.");
        assertThat(corrected.getDevices()).containsExactly("TM31");
        assertThat(stored.getRecipeSections().get(1).getName()).isEqualTo("Das Test...");
        assertThat(Files.readAllBytes(source)).isEqualTo(before);
        assertThat(Files.readAllBytes(archive)).isEqualTo(archived);
        stored.getRecipeSections().get(1).setInstructions(Arrays.asList("Owner's edited instructions."));
        assertThat(RezeptweltImportService.restoreArchivedStructure(source, stored)).isSameAs(stored);
        stored.setDocumentVersion("custom-version");
        assertThat(RezeptweltImportService.restoreArchivedStructure(source, stored)).isSameAs(stored);
    }

    @Test void rejectsIncompletePageExternalImagesAndCorruptPictures() {
        assertThatThrownBy(() -> RezeptweltImportService.parse("<h1>Login required</h1>", URI.create(URL))).isInstanceOf(IOException.class);
        assertThatThrownBy(() -> RezeptweltImportService.parse(FIXTURE.replace("d1a52lafkyga3q.cloudfront.net", "127.0.0.1"), URI.create(URL))).isInstanceOf(IOException.class);
        assertThatThrownBy(() -> RezeptweltImportService.decodeImage(new byte[]{1,2,3})).isInstanceOf(IOException.class);
    }

    @Test void writesCompleteSourceBookWithoutImageOrPublicationAndDeduplicates() throws Exception {
        ApplicationConfiguration config = new ApplicationConfiguration(); config.setDataRootPath(root);
        ByteArrayOutputStream png = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(500, 300, BufferedImage.TYPE_INT_RGB), "png", png);
        int[] requests = {0};
        RezeptweltImportService service = new RezeptweltImportService(config) {
            @Override protected byte[] download(URI uri, boolean image, int max) { requests[0]++; return image ? png.toByteArray() : FIXTURE.getBytes(java.nio.charset.StandardCharsets.UTF_8); }
        };
        Map<String, Object> first = service.importRecipe(URL);
        assertThat(first.get("alreadyImported")).isEqualTo(false);
        assertThat(service.importRecipe(URL).get("alreadyImported")).isEqualTo(true);
        assertThat(requests[0]).isEqualTo(2);
        Path book = root.resolve(RezeptweltImportService.BOOK);
        assertThat(book.resolve("recipe/" + first.get("id") + ".yaml")).exists();
        assertThat(ImageIO.read(book.resolve("recipe/" + first.get("id") + ".jpg").toFile()).getWidth()).isEqualTo(500);
        assertThat(ImageIO.read(book.resolve("export/material/photo/150x150/" + first.get("id") + ".jpg").toFile()).getWidth()).isEqualTo(150);
        assertThat(root.resolve(".published-image")).doesNotExist();
        assertThat(book.resolve(RezeptweltImportService.BOOK + ".iso")).doesNotExist();
        assertThat(new ObjectMapper().readTree(book.resolve(RezeptweltImportService.BOOK + ".json").toFile())).hasSize(1);
    }

    @Test void downloadFailureNeverIndexesIncompleteRecipe() throws Exception {
        ApplicationConfiguration config = new ApplicationConfiguration(); config.setDataRootPath(root);
        RezeptweltImportService service = new RezeptweltImportService(config) {
            @Override protected byte[] download(URI uri, boolean image, int max) throws IOException {
                if (image) throw new IOException("Synthetic network failure");
                return FIXTURE.getBytes(java.nio.charset.StandardCharsets.UTF_8);
            }
        };
        assertThatThrownBy(() -> service.importRecipe(URL)).isInstanceOf(IOException.class);
        assertThat(root.resolve(RezeptweltImportService.BOOK + "/" + RezeptweltImportService.BOOK + ".json")).doesNotExist();
    }

    @Test @EnabledIfSystemProperty(named="rezeptwelt.live", matches="true")
    void liveOwnerExampleDownloadsAsManualTextRecipe() throws Exception {
        ApplicationConfiguration config = new ApplicationConfiguration(); config.setDataRootPath(root);
        Map<String, Object> result = new RezeptweltImportService(config).importRecipe(URL);
        Path source = root.resolve(RezeptweltImportService.BOOK + "/recipe/" + result.get("id") + ".yaml");
        com.fasterxml.jackson.databind.JsonNode recipe = new ObjectMapper().readTree(source.toFile());
        assertThat(recipe.path("devices").get(0).asText()).isEqualTo("TM31");
        int ingredients = 0, instructions = 0;
        for (com.fasterxml.jackson.databind.JsonNode section : recipe.path("recipeSections")) {
            ingredients += section.path("ingredients").size(); instructions += section.path("instructions").size();
        }
        assertThat(ingredients).isEqualTo(14); assertThat(instructions).isEqualTo(5);
        assertThat(recipe.toString()).doesNotContain("<script", "[3 Sek.");
        System.out.println("Live Rezeptwelt import verified: 14 ingredients, 5 instruction entries, original TM31, no USB publication.");
    }
}
