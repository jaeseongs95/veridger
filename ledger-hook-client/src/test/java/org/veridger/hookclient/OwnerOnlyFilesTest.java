// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hookclient;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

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
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.files.FileProtection;
import org.veridger.files.PathGuards;
import org.veridger.files.ProcessAccount;
import org.veridger.files.ServicePrincipalAcl;
import org.veridger.files.WellKnownAccount;
import org.veridger.files.WellKnownAccounts;
import org.veridger.testing.BroadAccess;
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

    /** The group of everyone by the name that this host gives it: the name depends on the language of Windows. */
    private static UserPrincipal everyone() throws IOException {
        return ServicePrincipalAcl.principal(FileSystems.getDefault(), WellKnownAccount.EVERYONE, WellKnownAccounts.host());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2407")
    @Test
    @DisplayName("a folder, a written file, a lock file and an empty file made by OwnerOnlyFiles under an open parent are open to no "
            + "other account (POSIX rwx------ / rw-------, or an ACL with the owner only)")
    void everythingItMakesIsOwnerOnly() throws IOException {
        Path openParent = Files.createDirectory(root.resolve("open-parent"));
        Set<String> views = FileSystems.getDefault().supportedFileAttributeViews();
        if (views.contains("posix")) {
            Files.setPosixFilePermissions(openParent, Set.of(
                    PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE, PosixFilePermission.OWNER_EXECUTE,
                    PosixFilePermission.GROUP_READ, PosixFilePermission.GROUP_EXECUTE,
                    PosixFilePermission.OTHERS_READ, PosixFilePermission.OTHERS_EXECUTE));
            assertThat(protection().openExposure(openParent)).as("the check sees an open path").isPresent();
        } else if (views.contains("acl")) {
            AclFileAttributeView view = Files.getFileAttributeView(openParent, AclFileAttributeView.class);
            List<AclEntry> widened = new ArrayList<>(view.getAcl());
            widened.add(AclEntry.newBuilder()
                    .setType(AclEntryType.ALLOW)
                    .setPrincipal(everyone())
                    .setPermissions(Set.of(AclEntryPermission.READ_DATA))
                    .setFlags(AclEntryFlag.FILE_INHERIT, AclEntryFlag.DIRECTORY_INHERIT)
                    .build());
            view.setAcl(widened);
            assertThat(protection().openExposure(openParent)).as("the check sees an open path").isPresent();
        }

        Path folder = openParent.resolve("a").resolve("b");
        files().createDirectories(folder);
        files().writeNew(folder.resolve("written"), "x".getBytes());
        try (FileChannel lock = files().openLockFile(folder.resolve("lock"))) {
            assertThat(lock.isOpen()).isTrue();
        }
        assertThat(files().createIfMissing(folder.resolve("empty"))).as("the first call creates it").isTrue();
        assertThat(files().createIfMissing(folder.resolve("empty"))).as("the second finds it").isFalse();

        for (Path path : new Path[] {folder.getParent(), folder, folder.resolve("written"), folder.resolve("lock"), folder.resolve("empty")}) {
            assertThat(protection().openExposure(path)).as(path.toString()).isEmpty();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2409")
    @Test
    @DisplayName("a file that exists is never overwritten by writeNew (CREATE_NEW), and the lock file that exists is opened as it is, for a lock")
    void existingFilesAreKept() throws IOException {
        Path file = root.resolve("file");
        files().writeNew(file, "first".getBytes());
        assertThatThrownBy(() -> files().writeNew(file, "second".getBytes())).isInstanceOf(FileAlreadyExistsException.class);
        assertThat(Files.readString(file)).isEqualTo("first");
        try (FileChannel again = files().openLockFile(file); FileLock held = again.tryLock()) {
            assertThat(again.size()).isEqualTo(5);
            assertThat(held).isNotNull();
        }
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
    @DisplayName("a folder that another program makes at the same moment, after it was seen to be missing, is used as it is and the rest of the path is made")
    void aFolderMadeByAnotherProgramMeanwhileIsUsed() throws IOException {
        Path outer = root.resolve("outer");
        Path target = outer.resolve("state");
        FaultFileSystem racing = new FaultFileSystem(FileSystems.getDefault())
                .before(FaultFileSystem.Operation.CREATE_DIRECTORY, missing -> files().createDirectories(missing));

        files().createDirectories(racing.wrap(target));

        assertThat(target).isDirectory();
        assertThat(protection().openExposure(outer)).isEmpty();
        assertThat(protection().openExposure(target)).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7951")
    @Test
    @DisplayName("an existing folder or file that another account can change is refused: the folder itself, a folder between the home and "
            + "it, the lock file and the log file")
    void whatAnotherAccountCanChangeIsRefused() throws IOException {
        assumeTrue(BroadAccess.supported(root), "another account is kept out by permissions or ACLs");
        Path open = Files.createDirectory(root.resolve("open"));
        Path state = Files.createDirectory(open.resolve("state"));
        Path file = Files.createFile(root.resolve("file"));
        BroadAccess.open(open);
        BroadAccess.open(file);

        assertChangeableIsRefused(() -> files().createDirectories(open));
        assertChangeableIsRefused(() -> files().createDirectoriesBelow(root, state));
        assertChangeableIsRefused(() -> files().openLockFile(file).close());
        assertChangeableIsRefused(() -> files().createIfMissing(file));
    }

    private static void assertChangeableIsRefused(ThrowingCallable use) {
        assertThatThrownBy(use).isInstanceOf(FileSystemException.class).hasMessageContaining("another account can change it");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7952")
    @Test
    @DisplayName("a link in the place of a folder is refused, also when it names no folder, when it lies between the home and the folder "
            + "and when it is made at the moment of the creation; the home itself may be a link")
    void aLinkInThePlaceOfAFolderIsRefused() throws IOException {
        Path target = Files.createDirectory(root.resolve("target"));
        Path link = root.resolve("link");
        DirectoryLinks.createDirectoryLink(link, target);
        Path gone = Files.createDirectory(root.resolve("gone"));
        Path dangling = root.resolve("dangling");
        DirectoryLinks.createDirectoryLink(dangling, gone);
        Files.delete(gone);
        FaultFileSystem racing = new FaultFileSystem(FileSystems.getDefault())
                .before(FaultFileSystem.Operation.CREATE_DIRECTORY, missing -> DirectoryLinks.createDirectoryLink(missing, target));

        assertThatThrownBy(() -> files().createDirectories(link)).isInstanceOf(PathGuards.LinkException.class);
        assertThatThrownBy(() -> files().createDirectories(dangling)).isInstanceOf(PathGuards.LinkException.class);
        assertThatThrownBy(() -> files().createDirectoriesBelow(root, link.resolve("state"))).isInstanceOf(PathGuards.LinkException.class);
        assertThatThrownBy(() -> files().createDirectories(racing.wrap(root.resolve("raced"))))
                .isInstanceOf(PathGuards.LinkException.class);
        assertThat(target).isEmptyDirectory();

        files().createDirectoriesBelow(link, link.resolve("state"));
        assertThat(target.resolve("state")).isDirectory();
    }
}
