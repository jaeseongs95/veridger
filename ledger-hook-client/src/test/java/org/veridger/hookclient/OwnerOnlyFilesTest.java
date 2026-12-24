// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hookclient;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.FileSystemException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryFlag;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.UserPrincipal;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.files.FileProtection;
import org.veridger.files.ProcessAccount;
import org.veridger.testing.DirectoryLinks;
import org.veridger.testing.files.FaultFileSystem;

/**
 * (owner only, capability not operating system name): the folder and the files of the state folder are reachable by
 * their owner alone, on the file system the machine has (POSIX permissions where it has them, an ACL where it has that).
 */
@VeridgerKind("UNIT")
class OwnerOnlyFilesTest {

    @TempDir
    Path root;

    private OwnerOnlyFiles files() throws IOException {
        return OwnerOnlyFiles.forFolder(root, ProcessAccount.name().orElse(""));
    }

    /** The protection check of the repository ({@code FileProtection}) for this file system: no exposure to another account. */
    private FileProtection protection() throws IOException {
        var views = FileSystems.getDefault().supportedFileAttributeViews();
        if (views.contains("posix")) {
            return new FileProtection.Posix();
        }
        if (views.contains("acl")) {
            return new FileProtection.Acl(FileSystems.getDefault().getUserPrincipalLookupService()
                    .lookupPrincipalByName(ProcessAccount.name().orElse("")));
        }
        return new FileProtection.Unprotected();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2407")
    @Test
    @DisplayName("a folder, a written file, a lock file and an empty file made by OwnerOnlyFiles are open to no other account (POSIX rwx------ / rw-------, or an ACL with the owner only)")
    void everythingItMakesIsOwnerOnly() throws IOException {
        Path folder = root.resolve("a").resolve("b");
        files().createDirectories(folder);
        files().writeNew(folder.resolve("written"), "x".getBytes());
        try (FileChannel lock = files().openLockFile(folder.resolve("lock"))) {
            assertThat(lock.isOpen()).isTrue();
        }
        assertThat(files().createIfMissing(folder.resolve("empty"))).as("the first call creates it").isTrue();
        assertThat(files().createIfMissing(folder.resolve("empty"))).as("the second finds it").isFalse();

        for (Path path : new Path[] {root.resolve("a"), folder, folder.resolve("written"), folder.resolve("lock"), folder.resolve("empty")}) {
            assertThat(protection().openExposure(path)).as(path.toString()).isEmpty();
        }
        // a path that is open to others is seen by the same check (the check is not vacuous on this file system)
        if (FileSystems.getDefault().supportedFileAttributeViews().contains("posix")) {
            Files.setPosixFilePermissions(folder.resolve("written"), java.util.Set.of(
                    java.nio.file.attribute.PosixFilePermission.OWNER_READ,
                    java.nio.file.attribute.PosixFilePermission.GROUP_READ));
            assertThat(protection().openExposure(folder.resolve("written"))).isPresent();
        } else if (FileSystems.getDefault().supportedFileAttributeViews().contains("acl")) {
            Path written = folder.resolve("written");
            UserPrincipal everyone = FileSystems.getDefault().getUserPrincipalLookupService()
                    .lookupPrincipalByName("Everyone");
            AclFileAttributeView view = Files.getFileAttributeView(written, AclFileAttributeView.class);
            List<AclEntry> widened = new ArrayList<>(view.getAcl());
            widened.add(AclEntry.newBuilder()
                    .setType(AclEntryType.ALLOW)
                    .setPrincipal(everyone)
                    .setPermissions(Set.of(AclEntryPermission.READ_DATA))
                    .build());
            view.setAcl(widened);
            assertThat(protection().openExposure(written))
                    .contains(new FileProtection.Exposure.AclPrincipal(everyone.getName()));
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2409")
    @Test
    @DisplayName("a file that exists is never overwritten by writeNew (CREATE_NEW), and the lock file that exists is opened as it is")
    void existingFilesAreKept() throws IOException {
        Path file = root.resolve("file");
        files().writeNew(file, "first".getBytes());
        assertThatThrownBy(() -> files().writeNew(file, "second".getBytes())).isInstanceOf(FileAlreadyExistsException.class);
        assertThat(Files.readString(file)).isEqualTo("first");
        try (FileChannel again = files().openLockFile(file)) {
            assertThat(again.size()).isEqualTo(5);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2410")
    @Test
    @DisplayName("a lock on the lock file is held by one channel at a time: a second tryLock on the same file does not get it (the startup lock of the clients)")
    void aLockIsHeldByOne() throws IOException {
        Path file = root.resolve("lock");
        try (FileChannel first = files().openLockFile(file); FileChannel second = files().openLockFile(file)) {
            FileLock held = first.tryLock();
            assertThat(held).isNotNull();
            // one JVM: the second channel on the same file reports the overlap as an exception, which the launcher treats as held
            assertThatThrownBy(second::tryLock).isInstanceOf(java.nio.channels.OverlappingFileLockException.class);
            held.release();
            FileLock after = second.tryLock();
            assertThat(after).isNotNull();
            after.release();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2406")
    @Test
    @DisplayName("missing parent directories created by createDirectories are each settled owner-only with no open exposure, even under an open parent")
    void missingParentDirectoriesAreSettledOwnerOnly() throws IOException {
        Path openParent = Files.createDirectory(root.resolve("open-parent"));
        Set<String> views = FileSystems.getDefault().supportedFileAttributeViews();
        if (views.contains("posix")) {
            Files.setPosixFilePermissions(openParent, Set.of(
                    PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE, PosixFilePermission.OWNER_EXECUTE,
                    PosixFilePermission.GROUP_READ, PosixFilePermission.GROUP_EXECUTE,
                    PosixFilePermission.OTHERS_READ, PosixFilePermission.OTHERS_EXECUTE));
        } else if (views.contains("acl")) {
            UserPrincipal everyone = FileSystems.getDefault().getUserPrincipalLookupService()
                    .lookupPrincipalByName("Everyone");
            AclFileAttributeView view = Files.getFileAttributeView(openParent, AclFileAttributeView.class);
            List<AclEntry> widened = new ArrayList<>(view.getAcl());
            widened.add(AclEntry.newBuilder()
                    .setType(AclEntryType.ALLOW)
                    .setPrincipal(everyone)
                    .setPermissions(Set.of(AclEntryPermission.READ_DATA))
                    .setFlags(AclEntryFlag.FILE_INHERIT, AclEntryFlag.DIRECTORY_INHERIT)
                    .build());
            view.setAcl(widened);
        }

        Path intermediate = openParent.resolve("a");
        Path leaf = intermediate.resolve("b");
        files().createDirectories(leaf);

        assertThat(intermediate).isDirectory();
        assertThat(leaf).isDirectory();
        assertThat(protection().openExposure(intermediate)).as(intermediate.toString()).isEmpty();
        assertThat(protection().openExposure(leaf)).as(leaf.toString()).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2405")
    @Test
    @DisplayName("createDirectories keeps an existing directory untouched and refuses an existing regular file")
    void existingDirectoryIsKeptAndExistingFileFails() throws IOException {
        Path existingDir = Files.createDirectory(root.resolve("existing-dir"));
        files().createDirectories(existingDir);
        assertThat(existingDir).isDirectory();

        Path existingFile = Files.writeString(root.resolve("existing-file"), "content");
        assertThatThrownBy(() -> files().createDirectories(existingFile))
                .isInstanceOf(FileAlreadyExistsException.class);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7250")
    @Test
    @DisplayName("createDirectories refuses a path that steps back over a link, which the normalized path would no longer show")
    void aStepBackOverALinkIsRefused() throws IOException {
        Path link = root.resolve("link");
        DirectoryLinks.createDirectoryLink(link, Files.createDirectories(root.resolve("real").resolve("deep")));

        assertThatThrownBy(() -> files().createDirectories(link.resolve("..").resolve("state")))
                .isInstanceOf(FileSystemException.class).hasMessageContaining("symbolic link or reparse point");
        assertThat(root.resolve("state")).doesNotExist();
        assertThat(root.resolve("real").resolve("state")).doesNotExist();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7251")
    @Test
    @DisplayName("a new folder that stays open to another account is deleted again, and its private parent is kept")
    void anExposedNewFolderIsDeleted() throws IOException {
        FaultFileSystem exposing = new FaultFileSystem(FileSystems.getDefault()).exposed(path -> path.endsWith("exposed"));
        Path folder = root.resolve("parent").resolve("exposed");
        Path exposed = exposing.wrap(folder);
        OwnerOnlyFiles ownerFiles = files();

        assertThatThrownBy(() -> ownerFiles.createDirectories(exposed)).isInstanceOf(IOException.class)
                .hasMessageContaining("could not be made private");
        assertThat(folder).doesNotExist();
        assertThat(folder.getParent()).isDirectory();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2408")
    @Test
    @DisplayName("3.0.1 concurrent createDirectories calls on the same new path never fail with a spurious FileAlreadyExistsException")
    void concurrentCreateDirectoriesNeverFails() throws Exception {
        OwnerOnlyFiles ownerFiles = files();
        int threads = 8;
        try (ExecutorService pool = Executors.newFixedThreadPool(threads)) {
            for (int round = 0; round < 10; round++) {
                Path target = root.resolve("race-" + round).resolve("nested").resolve("state");
                CyclicBarrier start = new CyclicBarrier(threads);
                List<Future<Path>> futures = new ArrayList<>();
                for (int i = 0; i < threads; i++) {
                    futures.add(pool.submit(() -> {
                        start.await();
                        ownerFiles.createDirectories(target);
                        return target;
                    }));
                }
                for (Future<Path> future : futures) {
                    future.get();
                }
                assertThat(target).isDirectory();
                assertThat(protection().openExposure(target)).isEmpty();
            }
        }
    }
}
