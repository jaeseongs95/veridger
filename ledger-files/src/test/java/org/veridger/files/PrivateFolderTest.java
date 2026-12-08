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
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.nio.file.attribute.UserPrincipal;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * R9-D0091 R9-D0092 (D-0045): the private folder of a program of the host (the folder with the owner password of the schema
 * updates) is made by the kind of the file system: {@code rwx------} and a refusal of a folder that group or other reach where there
 * are POSIX permissions, the ACL that the caller names where there are ACLs, and a refusal where there is neither. The caller's
 * accounts are looked up on a file system with ACLs only.
 */
class PrivateFolderTest {

    private static final FileSystem HOST = FileSystems.getDefault();

    /** The ACL of the folder: its owner alone (what the host has, so the test is as true on any host as it can be). */
    private static PrivateFolder.AclEntries ownerOnly(Path near, AtomicInteger asked) {
        return fileSystem -> {
            asked.incrementAndGet();
            UserPrincipal owner = Files.getOwner(near);
            return ServicePrincipalAcl.ownerOnly(owner, true);
        };
    }

    @Test
    @DisplayName("R9-D0091 R9-D0092 a folder that is missing is made private: rwx------ where there are POSIX permissions (the accounts are not looked up), an ACL of the named entries where there are ACLs, and no exposure is reported")
    void aMissingFolderIsMadePrivate(@TempDir Path temp) throws IOException {
        Assumptions.assumeTrue(FileKind.of(HOST) != FileKind.OTHER, "the file system has neither POSIX permissions nor ACLs");
        Path folder = temp.resolve("schema-update");
        AtomicInteger asked = new AtomicInteger();

        assertThat(PrivateFolder.ensure(folder, ownerOnly(temp, asked))).isEmpty();

        assertThat(folder).isDirectory();
        if (FileKind.of(HOST) == FileKind.POSIX) {
            assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(folder))).isEqualTo(FileModes.PRIVATE_DIRECTORY);
            assertThat(asked.get()).as("the accounts are looked up on a file system with ACLs only").isZero();
        } else {
            assertThat(asked.get()).isOne();
            assertThat(new FileProtection.Acl(Files.getOwner(temp)).openExposure(folder)).isEmpty();
        }
    }

    @Test
    @DisplayName("R9-D0091 R9-D0092 a folder that exists is used as it is where there are ACLs (the ACL replaces what it had) and is private afterwards")
    void anExistingFolderGetsTheAcl(@TempDir Path temp) throws IOException {
        Assumptions.assumeTrue(FileKind.of(HOST) == FileKind.ACL, "ACLs are replaced on a file system with ACLs only");
        Path folder = Files.createDirectory(temp.resolve("schema-update"));
        AtomicInteger asked = new AtomicInteger();

        assertThat(PrivateFolder.ensure(folder, ownerOnly(temp, asked))).isEmpty();

        assertThat(asked.get()).isOne();
        assertThat(new FileProtection.Acl(Files.getOwner(temp)).openExposure(folder)).isEmpty();
    }

    @Test
    @DisplayName("R9-D0091 R9-D0092 an existing folder that group or other can reach is refused, with the mode it has, and is not changed (POSIX); one that only its owner reaches passes")
    void anExistingOpenFolderIsRefused(@TempDir Path temp) throws IOException {
        Assumptions.assumeTrue(FileKind.of(HOST) == FileKind.POSIX, "modes exist on a POSIX file system only");
        Path open = Files.createDirectory(temp.resolve("open"));
        Files.setPosixFilePermissions(open, PosixFilePermissions.fromString("rwxr-xr-x"));
        Path closed = Files.createDirectory(temp.resolve("closed"));
        Files.setPosixFilePermissions(closed, PosixFilePermissions.fromString(FileModes.PRIVATE_DIRECTORY));

        assertThat(PrivateFolder.ensure(open, ownerOnly(temp, new AtomicInteger())))
                .contains(new FileProtection.Exposure.PosixMode("rwxr-xr-x"));
        assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(open))).isEqualTo("rwxr-xr-x");
        assertThat(PrivateFolder.ensure(closed, ownerOnly(temp, new AtomicInteger()))).isEmpty();
    }

    @Test
    @DisplayName("R9-D0091 R9-D0092 a file system with neither POSIX permissions nor ACLs is refused before anything is created or looked up")
    void aFileSystemWithNeitherIsRefused(@TempDir Path temp) {
        Path folder = temp.resolve("schema-update");
        AtomicInteger asked = new AtomicInteger();

        assertThatThrownBy(() -> PrivateFolder.ensure(folder, FileKind.OTHER, ownerOnly(temp, asked)))
                .isInstanceOf(IOException.class).hasMessageContaining("neither POSIX permissions nor ACLs");

        assertThat(folder).doesNotExist();
        assertThat(asked.get()).isZero();
    }

    @Test
    @DisplayName("ensure refuses symbolic links, directory junctions, and existing regular files without altering the target")
    void refusesLinksJunctionsAndRegularFiles(@TempDir Path temp) throws IOException {
        Assumptions.assumeTrue(FileKind.of(HOST) != FileKind.OTHER, "the file system has neither POSIX permissions nor ACLs");
        Path regularFile = Files.createFile(temp.resolve("plain-file"));
        assertThatThrownBy(() -> PrivateFolder.ensure(regularFile, ownerOnly(temp, new AtomicInteger())))
                .isInstanceOf(FileSystemException.class);

        Path target = Files.createDirectory(temp.resolve("real-target"));
        List<AclEntry> targetAclBefore = null;
        if (FileKind.of(HOST) == FileKind.ACL) {
            UserPrincipal everyone = HOST.getUserPrincipalLookupService().lookupPrincipalByName("Everyone");
            AclFileAttributeView view = Files.getFileAttributeView(target, AclFileAttributeView.class);
            List<AclEntry> widened = new ArrayList<>(view.getAcl());
            widened.add(AclEntry.newBuilder().setType(AclEntryType.ALLOW).setPrincipal(everyone)
                    .setPermissions(Set.of(AclEntryPermission.READ_DATA)).build());
            view.setAcl(widened);
            targetAclBefore = AclAccess.read(target);
        } else {
            Files.setPosixFilePermissions(target, PosixFilePermissions.fromString("rwxr-xr-x"));
        }

        Path link = temp.resolve("linked-folder");
        DirectoryLinks.createDirectoryLink(link, target);
        try {
            AtomicInteger asked = new AtomicInteger();
            assertThatThrownBy(() -> PrivateFolder.ensure(link, ownerOnly(temp, asked)))
                    .isInstanceOf(FileSystemException.class);
            assertThat(asked.get()).isZero();
            if (FileKind.of(HOST) == FileKind.ACL) {
                assertThat(AclAccess.read(target)).isEqualTo(targetAclBefore);
            } else {
                assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(target)))
                        .isEqualTo("rwxr-xr-x");
            }
        } finally {
            Files.deleteIfExists(link);
        }
    }
}
