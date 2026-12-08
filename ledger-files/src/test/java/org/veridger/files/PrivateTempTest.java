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

/**
 * R9-D0091 R9-D0092 (D-0045): a temporary file or folder is private to its owner from its first moment, by the kind of the file
 * system of the host ({@code rw-------} and {@code rwx------} where there are POSIX permissions, the ACL of the folder it is made in
 * where there are ACLs), and no module but this one makes the permission attribute of it.
 */
class PrivateTempTest {

    private static final FileSystem HOST = FileSystems.getDefault();

    /** The protection that a private folder of the host has: no exposure to another account is found on what is made in it. */
    private static FileProtection protection(Path folder) throws IOException {
        if (FileKind.of(HOST) == FileKind.POSIX) {
            return new FileProtection.Posix();
        }
        UserPrincipal owner = Files.getOwner(folder);
        return new FileProtection.Acl(owner);
    }

    @Test
    @DisplayName("R9-D0091 R9-D0092 a private temporary file is a new empty regular file, rw------- where there are POSIX permissions and open to no other account where there are ACLs")
    void aTemporaryFileIsPrivate(@TempDir Path temp) throws IOException {
        Assumptions.assumeTrue(FileKind.of(HOST) != FileKind.OTHER, "the file system has neither POSIX permissions nor ACLs");
        FileProtection protection = protection(temp);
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
    @DisplayName("R9-D0091 R9-D0092 two temporary files of one folder are two files: a name is never used twice")
    void twoTemporaryFilesAreTwoFiles(@TempDir Path temp) throws IOException {
        Path first = PrivateTemp.file(temp, "private-", ".tmp");
        Path second = PrivateTemp.file(temp, "private-", ".tmp");

        assertThat(first).isNotEqualTo(second);
        assertThat(first).exists();
        assertThat(second).exists();
    }

    @Test
    @DisplayName("R9-D0091 R9-D0092 a private temporary folder is a new empty folder in the parent, rwx------ where there are POSIX permissions and open to no other account where there are ACLs")
    void aTemporaryFolderIsPrivate(@TempDir Path temp) throws IOException {
        Assumptions.assumeTrue(FileKind.of(HOST) != FileKind.OTHER, "the file system has neither POSIX permissions nor ACLs");
        FileProtection protection = protection(temp);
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
            assertThat(protection(folder).openExposure(folder)).isEmpty();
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
        FileProtection protection = protection(openParent);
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
    @DisplayName("R9-D0091 R9-D0092 the mode of a private folder is the one of the files module and is rwx------")
    void theModeOfAPrivateFolder() {
        assertThat(FileModes.PRIVATE_DIRECTORY).isEqualTo("rwx------");
        assertThat(FileModes.creation(HOST, FileModes.PRIVATE_DIRECTORY).length)
                .isEqualTo(FileKind.of(HOST) == FileKind.POSIX ? 1 : 0);
    }
}
