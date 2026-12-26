// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hookclient;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystemException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.files.FileProtection;
import org.veridger.files.ProcessAccount;
import org.veridger.testing.BroadAccess;
import org.veridger.testing.DirectoryLinks;
import org.veridger.testing.files.FaultFileSystem;
import org.veridger.testing.files.FaultFileSystem.Operation;

/** Error-path, concurrent-install race, and locked-build pruning tests for {@link ResidentRuntime}. */
@VeridgerKind("UNIT")
class ResidentRuntimeBoundaryTest {

    private static final FileTime OF_THE_OTHER_CLIENT = FileTime.from(Instant.parse("2020-01-01T00:00:00Z"));

    @TempDir
    Path home;

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2377")
    @Test
    @DisplayName("Installing from a missing source jar throws IOException and leaves no temporary files behind")
    void installMissingSourceJarFailsAndCleansPartialFile() throws IOException {
        OwnerOnlyFiles files = OwnerOnlyFiles.forFolder(
                home, ProcessAccount.name().orElse(""));
        ResidentRuntime runtime = new ResidentRuntime(home, files, Ticker.SYSTEM);
        ResidentJar missing = new ResidentJar(home.resolve("does-not-exist.jar"), "build-missing");

        assertThatThrownBy(() -> runtime.install(missing))
                .isInstanceOf(NoSuchFileException.class);

        Path buildFolder = home.resolve(".veridger").resolve("resident-runtime").resolve("build-missing");
        assertThat(buildFolder).isDirectory();
        try (Stream<Path> entries = Files.list(buildFolder)) {
            assertThat(entries).isEmpty();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2382")
    @Test
    @DisplayName("pruneOtherBuilds counts and retains build directories that cannot be removed while deleting removable old builds")
    void pruneOtherBuildsCountsUnremovableBuildsAndDeletesRemovableOnes() throws IOException {
        OwnerOnlyFiles files = OwnerOnlyFiles.forFolder(
                home, ProcessAccount.name().orElse(""));
        ResidentRuntime runtime = new ResidentRuntime(home, files, Ticker.SYSTEM);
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

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2380")
    @Test
    @DisplayName("install refuses linked build folders and pruneOtherBuilds unlinks directory links without deleting target contents")
    void linkAndJunctionDefenseInInstallAndPrune() throws IOException {
        OwnerOnlyFiles files = OwnerOnlyFiles.forFolder(
                home, ProcessAccount.name().orElse(""));
        ResidentRuntime runtime = new ResidentRuntime(home, files, Ticker.SYSTEM);
        Path sourceDir = Files.createDirectories(home.resolve("plugin"));
        Path sourceJar = sourceDir.resolve(ResidentJar.FILE_NAME);
        Files.writeString(sourceJar, "jar-bytes", StandardCharsets.UTF_8);

        Path kept = runtime.install(new ResidentJar(sourceJar, "build-keep"));
        Path runtimeRoot = kept.getParent().getParent();

        Path outside = Files.createDirectory(home.resolve("outside-target"));
        Path outsideFile = Files.writeString(outside.resolve("precious.txt"), "do-not-delete", StandardCharsets.UTF_8);

        Path linkedBuild = runtimeRoot.resolve("build-linked");
        DirectoryLinks.createDirectoryLink(linkedBuild, outside);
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

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7285")
    @Test
    @DisplayName("install and pruneOtherBuilds do not go through a .veridger folder that is a link, and leave what is behind it alone; "
            + "a home that is a link is used")
    void aLinkedStateFolderIsNotUsed() throws IOException {
        OwnerOnlyFiles files = OwnerOnlyFiles.forFolder(home, ProcessAccount.name().orElse(""));
        Path sourceJar = Files.writeString(home.resolve("source.jar"), "jar-bytes");
        Path realHome = Files.createDirectory(home.resolve("real-home"));
        Path linkedHome = home.resolve("linked-home");
        DirectoryLinks.createDirectoryLink(linkedHome, realHome);
        ResidentRuntime throughLinkedHome = new ResidentRuntime(linkedHome, files, Ticker.SYSTEM);
        assertThat(throughLinkedHome.install(new ResidentJar(sourceJar, "build-a"))).hasContent("jar-bytes");

        Path user = Files.createDirectory(home.resolve("user"));
        DirectoryLinks.createDirectoryLink(user.resolve(".veridger"), realHome.resolve(".veridger"));
        ResidentRuntime linkedState = new ResidentRuntime(user, files, Ticker.SYSTEM);
        for (String build : new String[] {"build-a", "build-b"}) {
            assertThatThrownBy(() -> linkedState.install(new ResidentJar(sourceJar, build))).isInstanceOf(FileSystemException.class)
                    .hasMessageContaining("symbolic link or reparse point");
        }
        assertThat(linkedState.pruneOtherBuilds("build-b")).isZero();
        assertThat(realHome.resolve(".veridger").resolve("resident-runtime")).isDirectoryContaining("glob:**build-a")
                .isDirectoryNotContaining("glob:**build-b");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7286")
    @Test
    @DisplayName("a copy that another client makes right before the move is kept, and a failure to delete the partial file is kept as "
            + "suppressed of the failure that stopped the copy")
    void aCopyOfAnotherClientIsKeptAndTheFirstFailureIsTold() throws IOException {
        Path sourceJar = Files.writeString(home.resolve("source.jar"), "mine");
        Path folder = home.resolve(".veridger").resolve("resident-runtime").resolve("build-raced");
        Path copy = folder.resolve(ResidentJar.FILE_NAME);
        FaultFileSystem racing = new FaultFileSystem(FileSystems.getDefault()).failing(Operation.MOVE, _ -> {
            try {
                Files.setLastModifiedTime(Files.writeString(copy, "mine"), OF_THE_OTHER_CLIENT);
            } catch (IOException failure) {
                throw new UncheckedIOException(failure);
            }
            return false;
        });
        OwnerOnlyFiles files = new OwnerOnlyFiles(new FileProtection.Unprotected());
        Path installed = new ResidentRuntime(racing.wrap(home), files, Ticker.SYSTEM).install(new ResidentJar(sourceJar, "build-raced"));
        assertThat(FaultFileSystem.real(installed)).isEqualTo(copy);
        assertThat(Files.getLastModifiedTime(copy)).as("the copy of the other client").isEqualTo(OF_THE_OTHER_CLIENT);
        try (Stream<Path> entries = Files.list(folder)) {
            assertThat(entries).as("the partial file is gone").containsExactly(copy);
        }

        FaultFileSystem failing = new FaultFileSystem(FileSystems.getDefault()).failing(Operation.MOVE, _ -> true)
                .failing(Operation.DELETE, _ -> true);
        ResidentRuntime failed = new ResidentRuntime(failing.wrap(home), files, Ticker.SYSTEM);
        assertThatThrownBy(() -> failed.install(new ResidentJar(sourceJar, "build-failed")))
                .hasMessage("simulated MOVE failure")
                .satisfies(failure -> assertThat(failure.getSuppressed()).extracting(Throwable::getMessage)
                        .containsExactly("simulated DELETE failure"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2379")
    @Test
    @DisplayName("pruneOtherBuilds returns zero for missing, empty, non-directory, or linked roots and removes or counts non-directory entries")
    void pruneOtherBuildsHandlesNonDirectoryRootStrayFilesDeleteFailureAndDisappearingEntries() throws IOException {
        OwnerOnlyFiles files = OwnerOnlyFiles.forFolder(
                home, ProcessAccount.name().orElse(""));
        ResidentRuntime runtime = new ResidentRuntime(home, files, Ticker.SYSTEM);

        // Missing runtime root -> 0
        assertThat(runtime.pruneOtherBuilds("build-keep")).isZero();

        // Non-directory file at runtime root -> 0
        Path veridgerDir = Files.createDirectories(home.resolve(".veridger"));
        Path rootPath = veridgerDir.resolve("resident-runtime");
        Files.writeString(rootPath, "not-a-directory", StandardCharsets.UTF_8);
        assertThat(runtime.pruneOtherBuilds("build-keep")).isZero();
        Files.delete(rootPath);

        // Empty runtime root -> 0
        Files.createDirectory(rootPath);
        assertThat(runtime.pruneOtherBuilds("build-keep")).isZero();

        // Stray regular file inside runtime root is removed directly
        Path strayFile = Files.writeString(rootPath.resolve("stray.txt"), "junk", StandardCharsets.UTF_8);
        assertThat(runtime.pruneOtherBuilds("build-keep")).isZero();
        assertThat(strayFile).doesNotExist();

        // Root reported as symbolic link or reparse/other -> pruneOtherBuilds refuses to walk and returns 0
        Path keepMe = Files.writeString(rootPath.resolve("keep-me.txt"), "safe", StandardCharsets.UTF_8);
        ResidentRuntime symRootRuntime = new ResidentRuntime(
                new FaultFileSystem(FileSystems.getDefault()).links(rootPath::equals).wrap(home),
                new OwnerOnlyFiles(new FileProtection.Unprotected()), Ticker.SYSTEM);
        assertThat(symRootRuntime.pruneOtherBuilds("build-keep")).isZero();
        assertThat(keepMe).exists();

        ResidentRuntime otherRootRuntime = new ResidentRuntime(
                new FaultFileSystem(FileSystems.getDefault()).others(rootPath::equals).wrap(home),
                new OwnerOnlyFiles(new FileProtection.Unprotected()), Ticker.SYSTEM);
        assertThat(otherRootRuntime.pruneOtherBuilds("build-keep")).isZero();
        assertThat(keepMe).exists();

        // Non-directory entry whose delete fails is counted as kept (1)
        ResidentRuntime failDelRuntime = new ResidentRuntime(
                new FaultFileSystem(FileSystems.getDefault()).failing(Operation.DELETE, _ -> true).wrap(home),
                new OwnerOnlyFiles(new FileProtection.Unprotected()), new FakeTicker());
        assertThat(failDelRuntime.pruneOtherBuilds("build-keep")).isEqualTo(1);
        assertThat(keepMe).exists();

        // Entry that disappears between directory listing and attribute read is treated as already removed
        ResidentRuntime vanishedRuntime = new ResidentRuntime(
                new FaultFileSystem(FileSystems.getDefault()).vanished(keepMe::equals).wrap(home),
                new OwnerOnlyFiles(new FileProtection.Unprotected()), Ticker.SYSTEM);
        assertThat(vanishedRuntime.pruneOtherBuilds("build-keep")).isZero();

        // Symbolic-link and reparse/other child entries are unlinked directly without descending
        ResidentRuntime symEntryRuntime = new ResidentRuntime(
                new FaultFileSystem(FileSystems.getDefault()).links(keepMe::equals).wrap(home),
                new OwnerOnlyFiles(new FileProtection.Unprotected()), Ticker.SYSTEM);
        assertThat(symEntryRuntime.pruneOtherBuilds("build-keep")).isZero();
        assertThat(keepMe).doesNotExist();

        Path otherEntry = Files.writeString(rootPath.resolve("other-entry"), "other", StandardCharsets.UTF_8);
        ResidentRuntime otherEntryRuntime = new ResidentRuntime(
                new FaultFileSystem(FileSystems.getDefault()).others(otherEntry::equals).wrap(home),
                new OwnerOnlyFiles(new FileProtection.Unprotected()), Ticker.SYSTEM);
        assertThat(otherEntryRuntime.pruneOtherBuilds("build-keep")).isZero();
        assertThat(otherEntry).doesNotExist();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2378")
    @Test
    @DisplayName("install rejects symbolic-link or reparse-point root and copy paths and refuses directory at copy target")
    void installRejectsLinkOrReparseAtRootAndCopyAndDirectoryAtCopy() throws IOException {
        Path sourceDir = Files.createDirectories(home.resolve("plugin"));
        Path sourceJar = Files.writeString(sourceDir.resolve(ResidentJar.FILE_NAME), "jar-bytes",
                StandardCharsets.UTF_8);
        Path rootPath = Files.createDirectories(home.resolve(".veridger").resolve("resident-runtime"));
        Path buildFolder = Files.createDirectory(rootPath.resolve("build-copy-check"));
        Path copyPath = Files.writeString(buildFolder.resolve(ResidentJar.FILE_NAME), "existing", StandardCharsets.UTF_8);

        // Root reported as symbolic link -> FileSystemException
        ResidentRuntime rootLinkRuntime = new ResidentRuntime(
                new FaultFileSystem(FileSystems.getDefault()).links(rootPath::equals).wrap(home),
                new OwnerOnlyFiles(new FileProtection.Unprotected()), Ticker.SYSTEM);
        assertThatThrownBy(() -> rootLinkRuntime.install(new ResidentJar(sourceJar, "build-copy-check")))
                .isInstanceOf(FileSystemException.class);

        // Copy reported as symbolic link -> it is refused
        ResidentRuntime copyLinkRuntime = new ResidentRuntime(
                new FaultFileSystem(FileSystems.getDefault()).links(copyPath::equals).wrap(home),
                new OwnerOnlyFiles(new FileProtection.Unprotected()), Ticker.SYSTEM);
        assertThatThrownBy(() -> copyLinkRuntime.install(new ResidentJar(sourceJar, "build-copy-check")))
                .isInstanceOf(FileSystemException.class);

        // Copy reported as reparse/other -> it is refused
        ResidentRuntime copyOtherRuntime = new ResidentRuntime(
                new FaultFileSystem(FileSystems.getDefault()).others(copyPath::equals).wrap(home),
                new OwnerOnlyFiles(new FileProtection.Unprotected()), Ticker.SYSTEM);
        assertThatThrownBy(() -> copyOtherRuntime.install(new ResidentJar(sourceJar, "build-copy-check")))
                .isInstanceOf(FileSystemException.class);

        // Directory masquerading as resident jar copy -> it is no copy of the program
        Files.delete(copyPath);
        Files.createDirectory(copyPath);
        OwnerOnlyFiles files = OwnerOnlyFiles.forFolder(
                home, ProcessAccount.name().orElse(""));
        ResidentRuntime realRuntime = new ResidentRuntime(home, files, Ticker.SYSTEM);
        assertThatThrownBy(() -> realRuntime.install(new ResidentJar(sourceJar, "build-copy-check")))
                .isInstanceOf(IOException.class);
        assertThat(copyPath).isDirectory();
    }

    /** The copy that an installation made, and the runtime that finds it at the next start. */
    private Path installed(ResidentRuntime runtime, ResidentJar jar) throws IOException {
        Path copy = runtime.install(jar);
        assertThat(runtime.install(jar)).as("the copy is used again").isEqualTo(copy);
        return copy;
    }

    private ResidentRuntime runtime() throws IOException {
        return new ResidentRuntime(home, OwnerOnlyFiles.forFolder(home, ProcessAccount.name().orElse("")), Ticker.SYSTEM);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7953")
    @Test
    @DisplayName("a copy that is not byte for byte the program file of the client is refused and stays as it is")
    void aCopyOfAnotherProgramIsRefused() throws IOException {
        ResidentJar jar = new ResidentJar(Files.writeString(home.resolve("source.jar"), "program"), "build-a");
        Path copy = installed(runtime(), jar);
        Files.writeString(copy, "progrom");

        assertThatThrownBy(() -> runtime().install(jar)).isInstanceOf(FileSystemException.class)
                .hasMessageContaining(copy.toString()).hasMessageContaining("not the program of this version");
        assertThat(copy).hasContent("progrom");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7954")
    @Test
    @DisplayName("a copy that another account can change is refused, and so is a copy in a folder that another account can change")
    void aCopyThatAnotherAccountCanChangeIsRefused() throws IOException {
        assumeTrue(BroadAccess.supported(home), "another account is kept out by permissions or ACLs");
        Path source = Files.writeString(home.resolve("source.jar"), "program");
        ResidentJar first = new ResidentJar(source, "build-a");
        BroadAccess.open(installed(runtime(), first));

        assertThatThrownBy(() -> runtime().install(first)).isInstanceOf(FileSystemException.class)
                .hasMessageContaining("another account can change it");

        ResidentJar second = new ResidentJar(source, "build-b");
        BroadAccess.open(installed(runtime(), second).getParent().getParent());
        assertThatThrownBy(() -> runtime().install(second)).isInstanceOf(FileSystemException.class)
                .hasMessageContaining("another account can change it");
    }
}
