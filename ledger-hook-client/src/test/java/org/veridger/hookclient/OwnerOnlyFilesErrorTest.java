// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hookclient;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.fail;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.files.FileProtection;
import org.veridger.files.ProcessAccount;
import org.veridger.testing.DirectoryLinks;
import org.veridger.testing.files.FaultFileSystem;
import org.veridger.testing.files.FaultFileSystem.Operation;

/** Error-recovery and race-branch regression tests for {@link OwnerOnlyFiles}. */
@VeridgerKind("UNIT")
class OwnerOnlyFilesErrorTest {

    @TempDir
    Path root;

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2404")
    @Test
    @DisplayName("Concurrent regular file creation during createDirectories rethrows FileAlreadyExistsException")
    void createDirectoriesRethrowsWhenConcurrentRaceCreatesRegularFile() {
        Path realTarget = root.resolve("raced-file");
        FaultFileSystem fs = new FaultFileSystem(FileSystems.getDefault())
                .before(Operation.CREATE_DIRECTORY, raced -> Files.writeString(raced, "intruder"));
        OwnerOnlyFiles ownerFiles = new OwnerOnlyFiles(new FileProtection.Unprotected());

        assertThatThrownBy(() -> ownerFiles.createDirectories(fs.wrap(realTarget)))
                .isInstanceOf(FileAlreadyExistsException.class);
        assertThat(realTarget).isRegularFile();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2401")
    @Test
    @DisplayName("Concurrent file creation during createIfMissing is absorbed cleanly")
    void createIfMissingAbsorbsConcurrentFileAlreadyExists() throws IOException {
        Path realTarget = root.resolve("raced-log");
        FaultFileSystem fs = new FaultFileSystem(FileSystems.getDefault()).before(Operation.WRITE, Files::createFile);
        OwnerOnlyFiles ownerFiles = new OwnerOnlyFiles(new FileProtection.Unprotected());

        assertThat(ownerFiles.createIfMissing(fs.wrap(realTarget))).as("the other process made it").isFalse();
        assertThat(realTarget).isRegularFile();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2402")
    @Test
    @DisplayName("writeNew deletes partial file when write fails and records suppressed exception if cleanup delete also fails")
    void writeNewCleansUpOnWriteFailureAndRecordsSuppressedDeleteFailure() {
        Path realClean = root.resolve("write-fail-clean");
        FaultFileSystem cleanFs = new FaultFileSystem(FileSystems.getDefault()).failingWrites();
        OwnerOnlyFiles ownerFiles = new OwnerOnlyFiles(new FileProtection.Unprotected());

        assertThatThrownBy(() -> ownerFiles.writeNew(cleanFs.wrap(realClean), "payload".getBytes(StandardCharsets.UTF_8)))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("simulated WRITE failure")
                .satisfies(failure -> assertThat(failure.getSuppressed()).isEmpty());
        assertThat(realClean).doesNotExist();

        Path realSuppressed = root.resolve("write-fail-suppressed");
        FaultFileSystem suppressedFs = new FaultFileSystem(FileSystems.getDefault())
                .failingWrites().failing(Operation.DELETE, _ -> true);

        assertThatThrownBy(() -> ownerFiles.writeNew(
                suppressedFs.wrap(realSuppressed), "payload".getBytes(StandardCharsets.UTF_8)))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("simulated WRITE failure")
                .satisfies(failure -> assertThat(failure.getSuppressed())
                        .hasSize(1)
                        .allSatisfy(suppressed -> assertThat(suppressed)
                                .isInstanceOf(IOException.class)
                                .hasMessageContaining("simulated DELETE failure")));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2403")
    @Test
    @DisplayName("openLockFile closes and deletes the created channel when protection verification fails, recording suppressed close and delete failures")
    void openLockFileClosesAndDeletesWhenSettleFails() throws IOException {
        OwnerOnlyFiles hostProtection = OwnerOnlyFiles.forFolder(
                root, ProcessAccount.name().orElse(""));
        Assumptions.assumeFalse(hostProtection.protection() instanceof FileProtection.Unprotected,
                "the file system has neither POSIX permissions nor ACLs: there is no protection that could fail");

        Path unsafe = root.resolve("unsafe.lock");
        FaultFileSystem exposed = new FaultFileSystem(FileSystems.getDefault()).exposed(unsafe::equals);
        assertThatThrownBy(() -> openAndClose(hostProtection, exposed.wrap(unsafe)))
                .isInstanceOf(IOException.class).hasMessageContaining("could not be made private")
                .satisfies(failure -> assertThat(failure.getSuppressed()).isEmpty());
        assertThat(exposed.fileChannels()).singleElement().satisfies(channel -> assertThat(channel.isOpen()).isFalse());
        assertThat(unsafe).doesNotExist();

        FaultFileSystem failingCleanup = new FaultFileSystem(FileSystems.getDefault())
                .exposed(unsafe::equals).failingCloses().failing(Operation.DELETE, _ -> true);
        assertThatThrownBy(() -> openAndClose(hostProtection, failingCleanup.wrap(unsafe)))
                .isInstanceOf(IOException.class).hasMessageContaining("could not be made private")
                .satisfies(failure -> {
                    assertThat(failure.getSuppressed()).hasSize(2);
                    assertThat(failure.getSuppressed()[0]).hasMessageContaining("simulated CLOSE failure");
                    assertThat(failure.getSuppressed()[1]).hasMessageContaining("simulated DELETE failure");
                });
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8086")
    @Test
    @DisplayName("a folder that could not be made private is not deleted through a link that has taken the place of the folder above it meanwhile")
    void createDirectoriesDeletesNothingBehindALink() throws IOException {
        OwnerOnlyFiles hostProtection = OwnerOnlyFiles.forFolder(root, ProcessAccount.name().orElse(""));
        Assumptions.assumeFalse(hostProtection.protection() instanceof FileProtection.Unprotected,
                "the file system has neither POSIX permissions nor ACLs: there is no protection that could fail");
        Path home = root.toRealPath();
        Path above = Files.createDirectory(home.resolve("above"));
        Path foreign = Files.createDirectories(home.resolve("outside").resolve("state"));
        Path state = above.resolve("state");
        FaultFileSystem swapped = new FaultFileSystem(FileSystems.getDefault()).exposed(path -> {
            if (path.equals(state) && Files.isDirectory(above, LinkOption.NOFOLLOW_LINKS) && !Files.exists(home.resolve("aside"))) {
                swap(above, home.resolve("aside"), home.resolve("outside"));
            }
            return path.equals(state);
        });

        assertThatThrownBy(() -> hostProtection.createDirectories(swapped.wrap(state))).isInstanceOf(IOException.class);

        assertThat(home.resolve("aside")).as("the folder above it was swapped").isDirectory();
        assertThat(foreign).isDirectory();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8142")
    @Test
    @DisplayName("a failure to close what a failure ends is added to that failure")
    void aFailureToCloseNeverTakesThePlaceOfTheFirst() {
        IOException first = new IOException("the first");
        IOException second = new IOException("the second");

        OwnerOnlyFiles.closeQuietly(() -> {
            throw second;
        }, first);

        assertThat(first.getSuppressed()).containsExactly(second);
    }

    private static void swap(Path folder, Path aside, Path linked) {
        try {
            Files.move(folder, aside);
            DirectoryLinks.createDirectoryLink(folder, linked);
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    /** Opens the lock file and closes it again; the cases expect the open to fail, so a lock file that opens fails them. */
    private static void openAndClose(OwnerOnlyFiles files, Path lockFile) throws IOException {
        try (FileChannel _ = files.openLockFile(lockFile)) {
            fail("the lock file %s opened", lockFile);
        }
    }
}
