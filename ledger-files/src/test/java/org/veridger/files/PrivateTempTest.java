// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.files;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.FileSystem;
import java.nio.file.FileSystemException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryFlag;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.nio.file.attribute.UserPrincipal;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.testing.DirectoryLinks;

/**
 * A temporary file or folder is private to its owner from its first moment, by the kind of the file
 * system of the host ({@code rw-------} and {@code rwx------} where there are POSIX permissions, the ACL of the folder it is made in
 * where there are ACLs), and no module but this one makes the permission attribute of it.
 */
class PrivateTempTest {

    private static final FileSystem HOST = FileSystems.getDefault();

    /** The protection that a private temp path of this process has: no exposure to another account is found on it. */
    private static FileProtection protection() throws IOException {
        if (FileKind.of(HOST) == FileKind.POSIX) {
            return new FileProtection.Posix();
        }
        return new FileProtection.Acl(ProcessAccount.principal(HOST));
    }

    @Test
    @DisplayName("A private temporary file is a new empty regular file, rw------- where there are POSIX permissions and open to no other account where there are ACLs")
    void aTemporaryFileIsPrivate(@TempDir Path temp) throws IOException {
        Assumptions.assumeTrue(FileKind.of(HOST) != FileKind.OTHER, "the file system has neither POSIX permissions nor ACLs");
        FileProtection protection = protection();
        Path folder = Files.createDirectory(temp.resolve("private"), protection.directoryAttributes());

        Path file = PrivateTemp.file(folder, "private-", ".tmp");

        assertThat(file).isRegularFile().hasParent(folder).isEmptyFile();
        assertThat(file.getFileName().toString()).startsWith("private-").endsWith(".tmp");
        assertThat(protection.openExposure(file)).isEmpty();
        if (FileKind.of(HOST) == FileKind.POSIX) {
            assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(file))).isEqualTo(FileModes.PRIVATE);
        }
    }

    @Test
    @DisplayName("Two temporary files of one folder are two files: a name is never used twice")
    void twoTemporaryFilesAreTwoFiles(@TempDir Path temp) throws IOException {
        Path first = PrivateTemp.file(temp, "private-", ".tmp");
        Path second = PrivateTemp.file(temp, "private-", ".tmp");

        assertThat(first).isNotEqualTo(second);
        assertThat(first).exists();
        assertThat(second).exists();
    }

    @Test
    @DisplayName("A private temporary folder is a new empty folder in the parent, rwx------ where there are POSIX permissions and open to no other account where there are ACLs")
    void aTemporaryFolderIsPrivate(@TempDir Path temp) throws IOException {
        Assumptions.assumeTrue(FileKind.of(HOST) != FileKind.OTHER, "the file system has neither POSIX permissions nor ACLs");
        FileProtection protection = protection();
        Path parent = Files.createDirectory(temp.resolve("private"), protection.directoryAttributes());

        Path folder = PrivateTemp.directory(parent, "ledger-seed");

        assertThat(folder).isEmptyDirectory().hasParent(parent);
        assertThat(folder.getFileName().toString()).startsWith("ledger-seed");
        assertThat(protection.openExposure(folder)).isEmpty();
        if (FileKind.of(HOST) == FileKind.POSIX) {
            assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(folder))).isEqualTo(FileModes.PRIVATE_DIRECTORY);
        }
    }

    @Test
    @DisplayName("a private temporary folder in the default temporary folder is owner-only on both POSIX and ACL file systems")
    void aTemporaryFolderInTheDefaultLocation() throws IOException {
        Assumptions.assumeTrue(FileKind.of(HOST) != FileKind.OTHER, "the file system has neither POSIX permissions nor ACLs");
        Path folder = PrivateTemp.directory("ledger-test-private");
        try {
            assertThat(folder).isEmptyDirectory();
            assertThat(folder.getFileName().toString()).startsWith("ledger-test-private");
            assertThat(protection().openExposure(folder)).isEmpty();
            if (FileKind.of(HOST) == FileKind.POSIX) {
                assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(folder)))
                        .isEqualTo(FileModes.PRIVATE_DIRECTORY);
            }
        } finally {
            Files.deleteIfExists(folder);
        }
    }

    @Test
    @DisplayName("temporary files and folders created inside an open parent remain owner-only and reject link parents")
    void temporaryPathsInsideOpenParentStayOwnerOnlyAndRefuseLinks(@TempDir Path temp) throws IOException {
        Assumptions.assumeTrue(FileKind.of(HOST) != FileKind.OTHER, "the file system has neither POSIX permissions nor ACLs");
        Path openParent = Files.createDirectory(temp.resolve("open-parent"));
        if (FileKind.of(HOST) == FileKind.ACL) {
            UserPrincipal everyone = HOST.getUserPrincipalLookupService().lookupPrincipalByName("Everyone");
            AclFileAttributeView view = Files.getFileAttributeView(openParent, AclFileAttributeView.class);
            List<AclEntry> widened = new ArrayList<>(view.getAcl());
            widened.add(AclEntry.newBuilder().setType(AclEntryType.ALLOW).setPrincipal(everyone)
                    .setPermissions(Set.of(AclEntryPermission.READ_DATA))
                    .setFlags(AclEntryFlag.FILE_INHERIT, AclEntryFlag.DIRECTORY_INHERIT).build());
            view.setAcl(widened);
        } else {
            Files.setPosixFilePermissions(openParent, PosixFilePermissions.fromString("rwxr-xr-x"));
        }

        Path file = PrivateTemp.file(openParent, "temp-", ".tmp");
        Path dir = PrivateTemp.directory(openParent, "temp-dir");
        FileProtection protection = protection();
        assertThat(protection.openExposure(file)).isEmpty();
        assertThat(protection.openExposure(dir)).isEmpty();

        Path junction = temp.resolve("linked-parent");
        DirectoryLinks.createDirectoryLink(junction, openParent);
        try {
            assertThatThrownBy(() -> PrivateTemp.file(junction, "bad-", ".tmp"))
                    .isInstanceOf(FileSystemException.class);
            assertThatThrownBy(() -> PrivateTemp.directory(junction, "bad-dir"))
                    .isInstanceOf(FileSystemException.class);
        } finally {
            Files.deleteIfExists(junction);
        }
    }

    @Test
    @DisplayName("The mode of a private folder is the one of the files module and is rwx------")
    void theModeOfAPrivateFolder() {
        assertThat(FileModes.PRIVATE_DIRECTORY).isEqualTo("rwx------");
        assertThat(FileModes.creation(HOST, FileModes.PRIVATE_DIRECTORY).length)
                .isEqualTo(FileKind.of(HOST) == FileKind.POSIX ? 1 : 0);
    }

    @Test
    @DisplayName("POSIX in-memory filesystem creates owner-only temp files and directories and rejects link, reparse, and non-directory parents")
    void posixInMemoryTempFileAndDirectoryCreationAndParentGuards() throws IOException {
        InMemoryFileSystem posix = new InMemoryFileSystem(InMemoryFileSystem.POSIX);
        Path parent = posix.path("/parent");
        posix.add(parent, true);

        Path createdFile = PrivateTemp.file(parent, "secret-", ".tmp");
        assertThat(posix.node(createdFile)).isNotNull();
        assertThat(posix.node(createdFile).directory).isFalse();
        assertThat(PosixFilePermissions.toString(posix.node(createdFile).permissions)).isEqualTo(FileModes.PRIVATE);

        Path createdDir = PrivateTemp.directory(parent, "work-");
        assertThat(posix.node(createdDir)).isNotNull();
        assertThat(posix.node(createdDir).directory).isTrue();
        assertThat(PosixFilePermissions.toString(posix.node(createdDir).permissions))
                .isEqualTo(FileModes.PRIVATE_DIRECTORY);

        Path linkParent = posix.path("/link-parent");
        posix.add(linkParent, true).link = true;
        assertThatThrownBy(() -> PrivateTemp.file(linkParent, "a-", ".tmp")).isInstanceOf(FileSystemException.class);
        assertThatThrownBy(() -> PrivateTemp.directory(linkParent, "a-")).isInstanceOf(FileSystemException.class);

        Path otherParent = posix.path("/other-parent");
        posix.add(otherParent, true).other = true;
        assertThatThrownBy(() -> PrivateTemp.file(otherParent, "a-", ".tmp")).isInstanceOf(FileSystemException.class);
        assertThatThrownBy(() -> PrivateTemp.directory(otherParent, "a-")).isInstanceOf(FileSystemException.class);

        Path fileParent = posix.path("/file-parent");
        posix.add(fileParent, false);
        assertThatThrownBy(() -> PrivateTemp.file(fileParent, "a-", ".tmp")).isInstanceOf(FileSystemException.class);
        assertThatThrownBy(() -> PrivateTemp.directory(fileParent, "a-")).isInstanceOf(FileSystemException.class);
    }

    @Test
    @DisplayName("ACL in-memory filesystem settles private temp paths, rejects link parents, and deletes created paths when post-creation settle detects exposure")
    void aclInMemoryTempPathsSettleAndCleanUpOnExposureFailure() throws IOException {
        String processUser = ProcessAccount.name().orElseThrow();

        // 1. Clean ACL creation succeeds for both file and directory and rejects link parent
        InMemoryFileSystem cleanAcl = new InMemoryFileSystem(InMemoryFileSystem.ACL).withUser(processUser);
        Path parent = cleanAcl.path("/acl-parent");
        cleanAcl.add(parent, true);

        Path createdFile = PrivateTemp.file(parent, "acl-", ".tmp");
        assertThat(cleanAcl.node(createdFile)).isNotNull();
        assertThat(cleanAcl.node(createdFile).directory).isFalse();
        assertThat(cleanAcl.node(createdFile).acl).isNotEmpty();

        Path createdDir = PrivateTemp.directory(parent, "acl-dir-");
        assertThat(cleanAcl.node(createdDir)).isNotNull();
        assertThat(cleanAcl.node(createdDir).directory).isTrue();
        assertThat(cleanAcl.node(createdDir).acl).isNotEmpty();

        Path linkParent = cleanAcl.path("/acl-link");
        cleanAcl.add(linkParent, true).link = true;
        assertThatThrownBy(() -> PrivateTemp.file(linkParent, "bad-", ".tmp")).isInstanceOf(FileSystemException.class);
        assertThatThrownBy(() -> PrivateTemp.directory(linkParent, "bad-")).isInstanceOf(FileSystemException.class);

        // 2. Persistent exposure after settle causes IOException and deletes the newly created temp file and directory
        InMemoryFileSystem exposedAcl = new InMemoryFileSystem(InMemoryFileSystem.ACL)
                .withUser(processUser)
                .withPersistentExposure("STRANGER");
        Path exposedParent = exposedAcl.path("/exposed-parent");
        exposedAcl.add(exposedParent, true);

        assertThatThrownBy(() -> PrivateTemp.file(exposedParent, "leak-", ".tmp"))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("exposed to another account");
        assertThat(exposedAcl.nodePaths()).containsExactly("/exposed-parent");

        assertThatThrownBy(() -> PrivateTemp.directory(exposedParent, "leak-dir-"))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("exposed to another account");
        assertThat(exposedAcl.nodePaths()).containsExactly("/exposed-parent");
    }

    @Test
    @DisplayName("default temp parent verification rejects symbolic link or junction parent and deletes the created directory")
    void defaultTempParentVerificationRefusesLinkAndCleansUp(@TempDir Path temp) throws IOException {
        Path target = Files.createDirectory(temp.resolve("real-tmp"));
        Path linkedTmp = temp.resolve("linked-tmp");
        DirectoryLinks.createDirectoryLink(linkedTmp, target);
        try {
            Path createdThroughLink = Files.createDirectory(linkedTmp.resolve("child-temp"));
            assertThatThrownBy(() -> PrivateTemp.verifyDefaultParent(createdThroughLink))
                    .isInstanceOf(FileSystemException.class);
            assertThat(target.resolve("child-temp")).doesNotExist();
        } finally {
            Files.deleteIfExists(linkedTmp);
        }
    }

    @Test
    @DisplayName("default temp parent verification refuses a path that has no parent folder")
    void defaultTempParentVerificationRefusesAPathWithoutParent() {
        Path withoutParent = Path.of("veridger-temp-without-parent");
        assertThatThrownBy(() -> PrivateTemp.verifyDefaultParent(withoutParent))
                .isInstanceOf(FileSystemException.class)
                .hasMessageContaining("has no parent");
        assertThat(withoutParent).doesNotExist();
    }
}
