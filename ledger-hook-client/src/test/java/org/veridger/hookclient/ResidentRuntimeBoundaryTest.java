// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hookclient;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystemException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.files.FileKind;
import org.veridger.files.FileProtection;
import org.veridger.files.ProcessAccount;

/** Error-path, concurrent-install race, and locked-build pruning tests for {@link ResidentRuntime}. */
class ResidentRuntimeBoundaryTest {

    @TempDir
    Path home;

    @Test
    @DisplayName("Installing from a missing source jar throws IOException and leaves no temporary files behind")
    void installMissingSourceJarFailsAndCleansPartialFile() throws IOException {
        OwnerOnlyFiles files = OwnerOnlyFiles.forFileSystem(
                FileSystems.getDefault(), ProcessAccount.name().orElse(""));
        ResidentRuntime runtime = new ResidentRuntime(home, files);
        ResidentJar missing = new ResidentJar(home.resolve("does-not-exist.jar"), "build-missing");

        assertThatThrownBy(() -> runtime.install(missing))
                .isInstanceOf(NoSuchFileException.class);

        Path buildFolder = home.resolve(".veridger").resolve("resident-runtime").resolve("build-missing");
        assertThat(buildFolder).isDirectory();
        try (Stream<Path> entries = Files.list(buildFolder)) {
            assertThat(entries).isEmpty();
        }
    }

    @Test
    @DisplayName("Concurrent install race where atomic move fails after another client placed the copy returns the existing copy and deletes the temporary file")
    void installRaceReturnsCopyPlacedByConcurrentClient() throws IOException {
        Path sourceDir = Files.createDirectories(home.resolve("plugin"));
        Path sourceJar = sourceDir.resolve(ResidentJar.FILE_NAME);
        Files.writeString(sourceJar, "resident-jar-payload", StandardCharsets.UTF_8);

        OwnerOnlyFilesErrorTest.FaultConfig faults = new OwnerOnlyFilesErrorTest.FaultConfig();
        faults.simulateConcurrentMoveRace = true;
        OwnerOnlyFilesErrorTest.FaultFileSystem fs = new OwnerOnlyFilesErrorTest.FaultFileSystem(
                FileSystems.getDefault(), faults);
        OwnerOnlyFiles files = new OwnerOnlyFiles(new FileProtection.Unprotected());
        ResidentRuntime runtime = new ResidentRuntime(fs.wrap(home), files);

        Path installed = runtime.install(new ResidentJar(sourceJar, "build-raced"));
        Path realBuildFolder = home.resolve(".veridger").resolve("resident-runtime").resolve("build-raced");
        Path realCopy = realBuildFolder.resolve(ResidentJar.FILE_NAME);

        assertThat(installed.toString()).isEqualTo(realCopy.toString());
        assertThat(realCopy).hasContent("resident-jar-payload");
        try (Stream<Path> entries = Files.list(realBuildFolder)) {
            assertThat(entries).containsExactly(realCopy);
        }
    }

    @Test
    @DisplayName("pruneOtherBuilds counts and retains build directories that cannot be removed while deleting removable old builds")
    void pruneOtherBuildsCountsUnremovableBuildsAndDeletesRemovableOnes() throws IOException {
        OwnerOnlyFiles files = OwnerOnlyFiles.forFileSystem(
                FileSystems.getDefault(), ProcessAccount.name().orElse(""));
        ResidentRuntime runtime = new ResidentRuntime(home, files);
        Path sourceDir = Files.createDirectories(home.resolve("plugin"));
        Path sourceJar = sourceDir.resolve(ResidentJar.FILE_NAME);
        Files.writeString(sourceJar, "jar-bytes", StandardCharsets.UTF_8);

        Path kept = runtime.install(new ResidentJar(sourceJar, "build-keep"));
        Path removable = runtime.install(new ResidentJar(sourceJar, "build-removable"));
        Path blocked = runtime.install(new ResidentJar(sourceJar, "build-blocked"));
        Path nonEmptyNested = Files.createDirectories(blocked.getParent().resolve("nested-in-use"));
        Files.writeString(nonEmptyNested.resolve("marker"), "busy", StandardCharsets.UTF_8);

        int remaining = runtime.pruneOtherBuilds("build-keep");

        assertThat(remaining).isEqualTo(1);
        assertThat(kept).isRegularFile();
        assertThat(removable.getParent()).doesNotExist();
        assertThat(blocked.getParent()).isDirectory();
        assertThat(nonEmptyNested.resolve("marker")).isRegularFile();
    }

    @Test
    @DisplayName("install refuses linked build folders and pruneOtherBuilds unlinks directory links without deleting target contents")
    void linkAndJunctionDefenseInInstallAndPrune() throws IOException {
        OwnerOnlyFiles files = OwnerOnlyFiles.forFileSystem(
                FileSystems.getDefault(), ProcessAccount.name().orElse(""));
        ResidentRuntime runtime = new ResidentRuntime(home, files);
        Path sourceDir = Files.createDirectories(home.resolve("plugin"));
        Path sourceJar = sourceDir.resolve(ResidentJar.FILE_NAME);
        Files.writeString(sourceJar, "jar-bytes", StandardCharsets.UTF_8);

        Path kept = runtime.install(new ResidentJar(sourceJar, "build-keep"));
        Path runtimeRoot = kept.getParent().getParent();

        Path outside = Files.createDirectory(home.resolve("outside-target"));
        Path outsideFile = Files.writeString(outside.resolve("precious.txt"), "do-not-delete", StandardCharsets.UTF_8);

        Path linkedBuild = runtimeRoot.resolve("build-linked");
        createDirectoryLink(linkedBuild, outside);
        try {
            assertThatThrownBy(() -> runtime.install(new ResidentJar(sourceJar, "build-linked")))
                    .isInstanceOf(FileSystemException.class);
            assertThat(runtime.pruneOtherBuilds("build-keep")).isZero();
            assertThat(linkedBuild).doesNotExist();
            assertThat(outsideFile).isRegularFile().hasContent("do-not-delete");
        } finally {
            Files.deleteIfExists(linkedBuild);
        }
    }

    private static void createDirectoryLink(Path link, Path target) throws IOException {
        try {
            Files.createSymbolicLink(link, target);
        } catch (IOException | UnsupportedOperationException | SecurityException unavailable) {
            if (FileKind.of(link.getFileSystem()) != FileKind.ACL) {
                throw unavailable;
            }
            Process process = new ProcessBuilder("cmd.exe", "/c", "mklink", "/J", link.toString(), target.toString())
                    .redirectErrorStream(true).start();
            try {
                String output;
                try (var reader = process.inputReader(StandardCharsets.UTF_8)) {
                    output = reader.lines().collect(Collectors.joining("\n"));
                }
                int exit = process.waitFor();
                if (exit != 0) {
                    throw new IOException("mklink /J failed (" + exit + "): " + output, unavailable);
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                process.destroyForcibly();
                throw new IOException("Interrupted while creating directory junction", interrupted);
            }
        }
    }
}
