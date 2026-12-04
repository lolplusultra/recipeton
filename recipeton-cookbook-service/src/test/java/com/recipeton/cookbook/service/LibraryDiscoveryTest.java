package com.recipeton.cookbook.service;

import com.recipeton.cookbook.config.ApplicationConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.*;

class LibraryDiscoveryTest {
    @TempDir Path root;

    Path book(String name) throws Exception {
        Path path = Files.createDirectories(root.resolve(name).resolve("recipe")).getParent();
        Files.writeString(path.resolve(name + ".json"), "[]");
        return path;
    }

    @Test void libraryIncludesLegacyAndImageFreeCollectionsButLegacyApiStillRequiresIso() throws Exception {
        Path legacy = book("Old");
        Files.writeString(legacy.resolve("Old.iso"), "image");
        Path imported = book("Local_Library");
        Path community = book(RezeptweltImportService.BOOK);
        ApplicationConfiguration config = new ApplicationConfiguration();
        config.setDataRootPath(root);
        CookbookService service = new CookbookService(config, new JsonResourceService());
        assertThat(service.getLibraryPaths()).containsExactlyInAnyOrder(legacy, imported, community);
        assertThat(service.getCookbookPaths()).containsExactly(legacy);
        assertThat(imported.resolve("Local_Library.iso")).doesNotExist();
        assertThatThrownBy(() -> service.doPublish("Local_Library"))
                .isInstanceOf(CookbookPublishException.class).hasMessageContaining("image missing");
    }

    @Test void partialWronglyNamedHiddenAndExcludedFoldersAreNotLibraryCollections() throws Exception {
        Path valid = book("Ready");
        book("Excluded");
        book(".conversion-cache");
        Files.createDirectories(root.resolve("Partial/recipe"));
        Path metadataOnly = Files.createDirectories(root.resolve("MetadataOnly"));
        Files.writeString(metadataOnly.resolve("MetadataOnly.json"), "[]");
        Path wrong = Files.createDirectories(root.resolve("Wrong/recipe")).getParent();
        Files.writeString(wrong.resolve("Other.json"), "[]");
        ApplicationConfiguration config = new ApplicationConfiguration();
        config.setDataRootPath(root);
        config.setDataRootPathExclusions(List.of("Excluded"));
        CookbookService service = new CookbookService(config, new JsonResourceService());
        assertThat(service.getLibraryPaths()).containsExactly(valid);
    }

    @Test void missingDataRootReturnsEmptyLibrary() throws Exception {
        ApplicationConfiguration config = new ApplicationConfiguration();
        config.setDataRootPath(root.resolve("Missing"));
        assertThat(new CookbookService(config, new JsonResourceService()).getLibraryPaths()).isEmpty();
    }
}
