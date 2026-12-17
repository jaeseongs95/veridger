// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.files;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.veridger.files.FilesFixtures.OWNER;

import java.io.IOException;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.AclEntry;
import java.util.List;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.files.InMemoryFileSystem.Node;

/** The link checks of the module: a symbolic link or a reparse point is refused by every read and change, never followed. */
class PathGuardsTest {

    @Test
    @DisplayName("requireNotLink gives the attributes of a plain path and refuses a link or a reparse point; readPlainIfPresent is empty "
            + "for a missing path; requirePlainDirectory gives the attributes of a folder and refuses a file")
    void theThreeChecks() throws IOException {
        InMemoryFileSystem files = new InMemoryFileSystem(InMemoryFileSystem.POSIX);
        Path folder = files.path("/folder");
        files.add(folder, true);
        Path file = files.path("/file");
        files.add(file, false);
        Path link = files.path("/link");
        files.add(link, false).link = true;
        Path junction = files.path("/junction");
        files.add(junction, true).other = true;

        assertThat(PathGuards.requireNotLink(file).isRegularFile()).isTrue();
        assertThat(PathGuards.readPlainIfPresent(folder)).hasValueSatisfying(attributes -> assertThat(attributes.isDirectory()).isTrue());
        assertThat(PathGuards.readPlainIfPresent(files.path("/missing"))).isEmpty();
        assertThat(PathGuards.requirePlainDirectory(folder).isDirectory()).isTrue();
        for (Path refused : new Path[] {link, junction}) {
            assertThatThrownBy(() -> PathGuards.requireNotLink(refused)).isInstanceOf(FileSystemException.class)
                    .hasMessageContaining("symbolic link or reparse point");
            assertThatThrownBy(() -> PathGuards.readPlainIfPresent(refused)).isInstanceOf(FileSystemException.class);
            assertThatThrownBy(() -> PathGuards.requirePlainDirectory(refused)).isInstanceOf(FileSystemException.class);
        }
        assertThatThrownBy(() -> PathGuards.requirePlainDirectory(file)).isInstanceOf(FileSystemException.class)
                .hasMessageContaining("not a directory");
        assertThatThrownBy(() -> PathGuards.requireNotLink(files.path("/missing"))).isInstanceOf(NoSuchFileException.class);
    }

    @Test
    @VeridgerCase(testRef = "org.veridger.files.FilesGuardsAndKindBoundaryTest.requireNoLinkAncestorsHandlesRootMissingAndNonDirectoryAncestors(Path)")
    @DisplayName("requireNoLinkAncestors passes a root, missing folders and a path without a root, and refuses a file, a link or a "
            + "reparse point above the path")
    void theFoldersAboveAPath(@TempDir Path temp) throws IOException {
        Path file = Files.writeString(temp.resolve("plain-file"), "data");
        InMemoryFileSystem files = new InMemoryFileSystem(InMemoryFileSystem.POSIX);
        files.add(files.path("/"), true);
        files.add(files.path("/etc"), true);
        files.add(files.path("/etc/link"), true).link = true;
        files.add(files.path("/etc/junction"), true).other = true;
        InMemoryFileSystem relative = new InMemoryFileSystem(InMemoryFileSystem.POSIX).withRelativePathsAsTheyAre();
        relative.add(relative.path("dir"), true);
        relative.add(relative.path("file"), false);

        PathGuards.requireNoLinkAncestors(temp.toAbsolutePath().getRoot());
        PathGuards.requireNoLinkAncestors(temp.resolve("not-yet-created").resolve("leaf.txt"));
        PathGuards.requireNoLinkAncestors(files.path("/etc/new/leaf"));
        PathGuards.requireNoLinkAncestors(relative.path("dir/leaf"));
        assertThatThrownBy(() -> PathGuards.requireNoLinkAncestors(file.resolve("child.txt"))).isInstanceOf(FileSystemException.class)
                .hasMessageContaining("not a directory");
        assertThatThrownBy(() -> PathGuards.requireNoLinkAncestors(relative.path("file/leaf"))).isInstanceOf(FileSystemException.class)
                .hasMessageContaining("not a directory");
        assertThatThrownBy(() -> PathGuards.requireNoLinkAncestors(files.path("/etc/link/leaf"))).isInstanceOf(FileSystemException.class);
        assertThatThrownBy(() -> PathGuards.requireNoLinkAncestors(files.path("/etc/junction/a/leaf")))
                .isInstanceOf(FileSystemException.class);
    }

    @Test
    @VeridgerCase(testRef = "org.veridger.files.InMemoryViewsTest.linkReparseNonDirectoryAndMissingViewGuards()")
    @DisplayName("every reader and changer of the module refuses a reparse point and changes nothing: the ACL access, the ACL protection, "
            + "the private folder, the POSIX access and protection and the modes; a file system that lists a view it does not hand "
            + "out is an IOException")
    void everyOperationRefusesAReparsePoint() {
        InMemoryFileSystem acl = new InMemoryFileSystem(InMemoryFileSystem.ACL);
        List<AclEntry> entries = new FileProtection.Acl(OWNER).entries(true);
        FileProtection.Acl protection = new FileProtection.Acl(OWNER);
        Path aclJunction = acl.path("C:/junction");
        Node aclNode = acl.add(aclJunction, true);
        aclNode.other = true;
        InMemoryFileSystem posix = new InMemoryFileSystem(InMemoryFileSystem.POSIX);
        Path posixJunction = posix.path("/junction");
        Node posixNode = posix.add(posixJunction, true);
        posixNode.other = true;
        InMemoryFileSystem noAclView = new InMemoryFileSystem(InMemoryFileSystem.ACL).withoutView("acl");
        Path plain = noAclView.path("C:/plain");
        noAclView.add(plain, true);

        assertThatThrownBy(() -> AclAccess.read(aclJunction)).isInstanceOf(FileSystemException.class);
        assertThatThrownBy(() -> AclAccess.set(aclJunction, entries)).isInstanceOf(FileSystemException.class);
        assertThatThrownBy(() -> AclAccess.restore(aclJunction, entries)).isInstanceOf(FileSystemException.class);
        assertThatThrownBy(() -> protection.openExposure(aclJunction)).isInstanceOf(FileSystemException.class);
        assertThatThrownBy(() -> protection.settle(aclJunction, true)).isInstanceOf(FileSystemException.class);
        assertThatThrownBy(() -> PrivateFolder.ensure(aclJunction, fs -> entries)).isInstanceOf(FileSystemException.class);
        assertThatThrownBy(() -> PosixAccess.give(posixJunction, FileModes.PRIVATE_DIRECTORY, null, null))
                .isInstanceOf(FileSystemException.class);
        assertThatThrownBy(() -> PosixAccess.read(posixJunction)).isInstanceOf(FileSystemException.class);
        assertThatThrownBy(() -> new FileProtection.Posix().openExposure(posixJunction)).isInstanceOf(FileSystemException.class);
        assertThat(aclNode.aclChanges + aclNode.ownerChanges + posixNode.permissionChanges + posixNode.ownerChanges).isZero();
        for (var call : new ThrowingCallable[] {() -> AclAccess.set(plain, entries),
                () -> AclAccess.read(plain), () -> AclAccess.restore(plain, entries), () -> protection.openExposure(plain)}) {
            assertThatThrownBy(call).isInstanceOf(IOException.class).hasMessageContaining("no ACLs");
        }
    }
}
