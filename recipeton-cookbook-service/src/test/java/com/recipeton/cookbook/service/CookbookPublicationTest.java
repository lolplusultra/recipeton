package com.recipeton.cookbook.service;

import com.recipeton.cookbook.config.ApplicationConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.*;

class CookbookPublicationTest {
    @TempDir Path root;

    @Test void recoveryConfirmationUsesActualLiveLunInsteadOfOnlyPublishedMarker() throws Exception {
        ApplicationConfiguration config = new ApplicationConfiguration();
        config.setDataRootPath(root.resolve("data"));
        config.setUsbSysRoot(root.resolve("sys"));
        Path book = Files.createDirectories(config.getDataRootPath().resolve("Old"));
        Path image = Files.writeString(book.resolve("Old.iso"), "image");
        Files.writeString(config.getDataRootPath().resolve(".published-image"), image.toString());
        CookbookService service = new CookbookService(config, new JsonResourceService());
        service.postConstruct();
        assertThat(service.isPublishedCookbookConfirmed("Old")).isFalse();
        Path module = Files.createDirectories(config.getUsbSysRoot().resolve("module/g_mass_storage"));
        Path lun = Files.createDirectories(config.getUsbSysRoot().resolve("class/udc/controller/gadget/lun0"));
        Files.writeString(module.resolve("initstate"), "live");
        Files.writeString(lun.resolve("file"), image.toString());
        assertThat(service.isPublishedCookbookConfirmed("Old")).isTrue();
        Files.writeString(module.resolve("initstate"), "going");
        assertThat(service.isPublishedCookbookConfirmed("Old")).isFalse();
    }

    @Test void safeUsbOperationsUseArgumentVectorsAndNeverModuleRemoval() throws Exception {
        ApplicationConfiguration config = new ApplicationConfiguration();
        config.setDataRootPath(root);
        List<List<String>> calls = new ArrayList<>();
        CookbookService service = new CookbookService(config, new JsonResourceService()) {
            @Override protected int executeUsbHelper(List<String> arguments) {
                calls.add(arguments);
                return 0;
            }
        };
        Path image = root.resolve("image with spaces; literal.iso");
        service.doMassStorageUmount();
        service.doMassStorageMount(image);
        assertThat(calls).containsExactly(List.of("disconnect"), List.of("publish", image.toAbsolutePath().toString()));
    }

    @Test void failedMountRestoresPreviousImageAndDurableState() throws Exception {
        ApplicationConfiguration config = new ApplicationConfiguration();
        config.setDataRootPath(root);
        for (String name : new String[]{"Old", "New"}) {
            Files.createDirectories(root.resolve(name));
            Files.writeString(root.resolve(name + "/" + name + ".iso"), name);
        }
        Files.writeString(root.resolve(".published-image"), root.resolve("Old/Old.iso").toString());
        FakeCookbooks service = new FakeCookbooks(config);
        service.postConstruct();
        assertThatThrownBy(() -> service.doPublish("New")).isInstanceOf(CookbookPublishException.class);
        assertThat(service.mounts).containsExactly("New.iso", "Old.iso");
        assertThat(service.getMountedCookbookId()).isEqualTo("Old");
        assertThat(Files.readString(root.resolve(".published-image"))).contains("Old.iso");
    }

    @Test void clearingUsbPersistsEmptySelectionWithoutDeletingImages() throws Exception {
        ApplicationConfiguration config = new ApplicationConfiguration();
        config.setDataRootPath(root);
        Files.createDirectories(root.resolve("Old"));
        Files.writeString(root.resolve("Old/Old.iso"), "old image");
        Files.writeString(root.resolve(".published-image"), root.resolve("Old/Old.iso").toString());
        FakeCookbooks service = new FakeCookbooks(config);
        service.postConstruct();
        service.doUnpublish();
        assertThat(service.getMountedCookbookId()).isNull();
        assertThat(Files.readString(root.resolve(".published-image"))).isBlank();
        assertThat(root.resolve("Old/Old.iso")).exists();
        FakeCookbooks restarted = new FakeCookbooks(config);
        restarted.postConstruct();
        assertThat(restarted.getMountedCookbookId()).isNull();
        assertThat(restarted.mounts).isEmpty();
    }

    @Test void cookbookIdsCannotEscapeTheDataRoot() throws Exception {
        ApplicationConfiguration config = new ApplicationConfiguration();
        config.setDataRootPath(root);
        FakeCookbooks service = new FakeCookbooks(config);
        assertThat(service.getCookbookPathsById(".." )).isEmpty();
        assertThat(service.getCookbookPathsById("../outside")).isEmpty();
    }

    @Test void missingImageIsRejectedBeforeAnyUsbOperation() throws Exception {
        ApplicationConfiguration config = new ApplicationConfiguration();
        config.setDataRootPath(root);
        Files.createDirectories(root.resolve("Missing"));
        FakeCookbooks service = new FakeCookbooks(config);
        service.postConstruct();
        assertThatThrownBy(() -> service.doPublish("Missing")).isInstanceOf(CookbookPublishException.class);
        assertThat(service.unmounts).isZero();
        assertThat(service.mounts).isEmpty();
    }

    static class FakeCookbooks extends CookbookService {
        List<String> mounts = new ArrayList<>();
        int unmounts;
        FakeCookbooks(ApplicationConfiguration config) { super(config, new JsonResourceService()); }
        @Override protected int doMassStorageUmount() { unmounts++; return 0; }
        @Override protected int doMassStorageMount(Path path) throws IOException {
            mounts.add(path.getFileName().toString());
            return path.getFileName().toString().equals("New.iso") ? 1 : 0;
        }
    }
}
