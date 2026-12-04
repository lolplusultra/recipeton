package com.recipeton.cookbook.service;

/*-
 * #%L
 * recipeton-cookbook-service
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

import com.recipeton.cookbook.config.ApplicationConfiguration;
import com.recipeton.cookbook.server.rest.ResourceNotFoundException;
import com.recipeton.cookbook.util.ProcessHelper;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.io.FilenameUtils;
import org.springframework.stereotype.Service;

import javax.annotation.PostConstruct;
import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;
import java.util.stream.Stream;

@Slf4j
@RequiredArgsConstructor
@Service
public class CookbookService {

    private final ApplicationConfiguration applicationConfiguration;
    private final JsonResourceService jsonResourceService;
    private final AtomicBoolean publishing = new AtomicBoolean();
    private String mountedCookbookId;

    protected int doMassStorageMount(Path path) throws IOException, InterruptedException {
        return executeUsbHelper(List.of("publish", path.toAbsolutePath().normalize().toString()));
    }

    protected int doMassStorageUmount() throws IOException, InterruptedException {
        return executeUsbHelper(List.of("disconnect"));
    }

    protected int executeUsbHelper(List<String> arguments) throws IOException, InterruptedException {
        Path helper = applicationConfiguration.getUsbHelperScript();
        if (!Files.isRegularFile(helper)) throw new IOException("Sicheres USB-Werkzeug fehlt; kein Fallback auf rmmod");
        java.util.ArrayList<String> command = new java.util.ArrayList<>(
                List.of("sudo", "-n", "/usr/bin/python3", helper.toAbsolutePath().toString()));
        command.addAll(arguments);
        return ProcessHelper.exec(command, line -> log.info("USB: {}", line), 30000);
    }

    private Path getPublishedImageStatePath() {
        return applicationConfiguration.getDataRootPath().resolve(".published-image");
    }

    /** Read the live LUN, not module parameters (which retain the boot image). */
    public boolean isPublishedCookbookConfirmed(String cookbookId) {
        if (!cookbookId.equals(mountedCookbookId)) return false;
        Path sys = applicationConfiguration.getUsbSysRoot();
        try {
            if (!Files.readString(sys.resolve("module/g_mass_storage/initstate")).trim().equals("live")) return false;
            List<Path> controllers;
            try (Stream<Path> paths = Files.list(sys.resolve("class/udc"))) { controllers = paths.collect(Collectors.toList()); }
            if (controllers.size() != 1) return false;
            String backing = Files.readString(controllers.get(0).resolve("gadget/lun0/file")).trim();
            if (backing.isEmpty()) return false;
            Path expected = applicationConfiguration.getDataRootPath().resolve(cookbookId)
                    .resolve(cookbookId + "." + applicationConfiguration.getCookbookImageExtension()).toRealPath();
            return expected.equals(Path.of(backing).toRealPath());
        } catch (IOException | RuntimeException error) {
            log.debug("Cannot confirm live USB cookbook", error);
            return false;
        }
    }

    private void persistPublishedImage(Path imagePath) throws IOException {
        Path statePath = getPublishedImageStatePath();
        Path temporaryStatePath = statePath.resolveSibling(statePath.getFileName() + ".tmp");
        String state = (imagePath == null ? "" : imagePath.toAbsolutePath().normalize()) + System.lineSeparator();

        Files.writeString(
                temporaryStatePath,
                state,
                StandardOpenOption.CREATE,
                StandardOpenOption.TRUNCATE_EXISTING,
                StandardOpenOption.WRITE);
        try {
            Files.move(
                    temporaryStatePath,
                    statePath,
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(temporaryStatePath, statePath, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private void restorePublishedCookbook() throws IOException {
        Path statePath = getPublishedImageStatePath();
        if (!Files.isRegularFile(statePath)) {
            return;
        }

        String state = Files.readString(statePath).trim();
        if (state.isEmpty()) {
            return;
        }

        Path dataRoot = applicationConfiguration.getDataRootPath().toAbsolutePath().normalize();
        Path imagePath = Path.of(state).toAbsolutePath().normalize();
        if (!imagePath.startsWith(dataRoot) || !Files.isRegularFile(imagePath)) {
            log.warn("Ignoring invalid published-image state. path={}", imagePath);
            return;
        }

        Path cookbookPath = imagePath.getParent();
        String cookbookId = getCookbookId(cookbookPath);
        Path expectedImagePath = cookbookPath.resolve(
                cookbookId + FilenameUtils.EXTENSION_SEPARATOR + applicationConfiguration.getCookbookImageExtension());
        if (imagePath.equals(expectedImagePath)) {
            mountedCookbookId = cookbookId;
            log.info("Restored published cookbook. id={}", cookbookId);
        } else {
            log.warn("Ignoring mismatched published-image state. path={}", imagePath);
        }
    }

    public synchronized void doPublish(String cookbookId) throws CookbookPublishException {
        Path cookbookPath = getCookbookPathsById(cookbookId).orElseThrow(() -> new ResourceNotFoundException("Could not find resource with id=" + cookbookId));
        Path cookbookImagePath = cookbookPath.resolve(cookbookId + FilenameUtils.EXTENSION_SEPARATOR + applicationConfiguration.getCookbookImageExtension());
        if (!Files.isRegularFile(cookbookImagePath)) throw new CookbookPublishException("Cookbook image missing", new IOException("Image missing"));

        log.info("doPublish id={}", cookbookId);
        if (publishing.compareAndSet(false, true)) {
            if (mountedCookbookId != null && mountedCookbookId.equals(cookbookId)) {
                log.warn("doPublish same cookbookPath. Ignoring. cookbookPath={}", mountedCookbookId);
                publishing.set(false);
                return;
            }

            String previousId = mountedCookbookId;
            try {
                int umountCode = doMassStorageUmount();
                log.debug("umount executed. code={}", umountCode);
                if (umountCode != 0 && previousId != null) throw new IOException("USB device could not be disconnected");
                int mountResult = doMassStorageMount(cookbookImagePath);
                log.debug("mount executed. code={}", mountResult);

                if (mountResult != 0) {
                    throw new IOException("g_mass_storage failed with exit code " + mountResult);
                }

                mountedCookbookId = cookbookId;
                persistPublishedImage(cookbookImagePath);
            } catch (InterruptedException | IOException e) {
                restoreAfterFailure(previousId);
                throw new CookbookPublishException("Publish failed for id=" + cookbookImagePath.getFileName() + " , reason=" + e.getMessage(), e);
            } finally {
                publishing.set(false);
            }
        } else {
            log.warn("Already publishing. Ignore. cookbookId={}", cookbookId);
        }
    }

    public synchronized void doUnpublish() throws CookbookPublishException {
        String previousId = mountedCookbookId;
        try {
            int result = doMassStorageUmount();
            if (result != 0 && previousId != null) throw new IOException("USB device could not be disconnected");
            persistPublishedImage(null);
            mountedCookbookId = null;
        } catch (IOException | InterruptedException error) {
            restoreAfterFailure(previousId);
            throw new CookbookPublishException("USB-Auswahl konnte nicht geleert werden", error);
        }
    }

    private void restoreAfterFailure(String previousId) {
        mountedCookbookId = null;
        try {
            doMassStorageUmount();
            if (previousId != null) {
                Path previous = applicationConfiguration.getDataRootPath().resolve(previousId).resolve(previousId + "." + applicationConfiguration.getCookbookImageExtension());
                if (doMassStorageMount(previous) != 0) throw new IOException("Previous image could not be restored");
                mountedCookbookId = previousId;
                persistPublishedImage(previous);
            } else persistPublishedImage(null);
        } catch (IOException | InterruptedException rollbackError) {
            log.error("Failed to restore previous USB cookbook", rollbackError);
            try { persistPublishedImage(null); } catch (IOException ignored) { log.error("Cannot clear published state", ignored); }
        }
    }

    public Optional<Path> getCookbookContentPath(String cookbookId) {
        return getCookbookPathsById(cookbookId).map(p -> p.resolve(FilenameUtils.getBaseName(p.getFileName().toString()) + FilenameUtils.EXTENSION_SEPARATOR + applicationConfiguration.getCookbookContentsExtension()));
    }

    public String getCookbookId(Path path) {
        return FilenameUtils.getBaseName(path.getFileName().toString());
    }

    /** Recipe sources are library data, not necessarily publishable images. */
    public List<Path> getLibraryPaths() throws IOException {
        Path root = applicationConfiguration.getDataRootPath();
        if (!Files.isDirectory(root)) return Collections.emptyList();
        try (Stream<Path> paths = Files.list(root)) {
            return paths.filter(p -> Files.isDirectory(p) && !Files.isSymbolicLink(p))
                    .filter(p -> p.getFileName().toString().matches("[A-Za-z0-9][A-Za-z0-9_-]{0,127}"))
                    .filter(p -> !applicationConfiguration.getDataRootPathExclusions().contains(p.getFileName().toString()))
                    .filter(p -> Files.isRegularFile(p.resolve(p.getFileName() + "." + applicationConfiguration.getCookbookContentsExtension())))
                    .filter(p -> !Files.isSymbolicLink(p.resolve(p.getFileName() + "." + applicationConfiguration.getCookbookContentsExtension())))
                    .filter(p -> Files.isDirectory(p.resolve("recipe")) && !Files.isSymbolicLink(p.resolve("recipe")))
                    .collect(Collectors.toList());
        }
    }

    /** Legacy whole-book API: only collections that actually have an image. */
    public List<Path> getCookbookPaths() throws IOException {
        if (Files.exists(applicationConfiguration.getDataRootPath())) {
            try (Stream<Path> paths = Files.walk(applicationConfiguration.getDataRootPath(), 2)) {
                return paths
                    .filter(p -> FilenameUtils.isExtension(p.getFileName().toString().toLowerCase(), applicationConfiguration.getCookbookImageExtension()))
                    .filter(p -> p.getParent().getFileName().toString().equals(FilenameUtils.getBaseName(p.getFileName().toString())))
                    .map(Path::getParent)
                    .filter(p -> !applicationConfiguration.getDataRootPathExclusions().contains(FilenameUtils.getBaseName(p.getFileName().toString())))
                    .collect(Collectors.toList());
            }
        }
        return Collections.emptyList();
    }

    public Optional<Path> getCookbookPathsById(String cookbookId) {
        if (cookbookId == null || !cookbookId.matches("[A-Za-z0-9][A-Za-z0-9_-]{0,127}")) {
            return Optional.empty();
        }
        Path fullPath = applicationConfiguration.getDataRootPath().resolve(cookbookId);
        if (Files.exists(fullPath)) {
            return Optional.of(fullPath);
        } else {
            return Optional.empty();
        }
    }

    public Optional<Path> getCookbookRecipeDefinitionPath(String cookbookId, String recipeId) {
        return getCookbookPathsById(cookbookId).map(p -> p.resolve("recipe").resolve(recipeId + ".yaml"));
    }

    public Optional<Path> getCookbookRecipeImagePath(String cookbookId, String recipeId) {
        // Should validate that absolute path hangs from data
        return getCookbookPathsById(cookbookId).map(p -> p.resolve("recipe").resolve(recipeId + ".jpg"));
    }

    public Optional<Path> getCookbookRecipeThumbnailPath(String cookbookId, String recipeId) {
        // Should validate that absolute path hangs from data
        return getCookbookPathsById(cookbookId).map(p -> p.resolve("export/material/photo/150x150").resolve(recipeId + ".jpg"));
    }

    public String getMountedCookbookId() {
        return mountedCookbookId;
    }

    public List<RecipeSummary> getRecipeSummaries(String cookbookId) throws IOException {
        Path path = getCookbookContentPath(cookbookId).orElseThrow(() -> new ResourceNotFoundException("Could not find resource with id=" + cookbookId));
        return jsonResourceService.readCollection(path, RecipeSummary.class);
    }

    @PostConstruct
    public void postConstruct() throws IOException {
        Files.createDirectories(applicationConfiguration.getDataRootPath());
        restorePublishedCookbook();
    }

    @Data
    public static class RecipeSummary {
        private String uid;
        private String title;
        private List<String> keywords;
    }
}
