// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.files;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.FileSystem;
import java.nio.file.FileSystemException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryFlag;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.nio.file.attribute.UserPrincipal;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.testing.DirectoryLinks;

/**
 * A real link of the host is never followed by the module: a symbolic link where the host lets this account make one, else an NTFS
 * directory junction that cmd.exe makes (so these tests start processes). What the link points at is read before and after and stays
 * as it was.
 */
@VeridgerKind("CLI")
class FilesLinkTest {

    private static final FileSystem HOST = FileSystems.getDefault();

    /** The kind of the volume of the temporary folder, where the folders of these tests are made. */
    private static FileKind kind() {
        try {
            return FileKind.of(Path.of(System.getProperty("java.io.tmpdir")));
        } catch (IOException unknown) {
            throw new UncheckedIOException(unknown);
        }
    }

    /** Opens {@code target} to every account: an inherited read entry of Everyone (ACL) or the mode rwxr-xr-x (POSIX). */
    private static void openToEveryone(Path target) throws IOException {
        if (kind() == FileKind.ACL) {
            UserPrincipal everyone = ServicePrincipalAcl.principal(HOST, WellKnownAccount.EVERYONE, WellKnownAccounts.host());
            List<AclEntry> widened = new ArrayList<>(AclAccess.read(target));
            widened.add(AclEntry.newBuilder().setType(AclEntryType.ALLOW).setPrincipal(everyone)
                    .setPermissions(Set.of(AclEntryPermission.READ_DATA))
                    .setFlags(AclEntryFlag.FILE_INHERIT, AclEntryFlag.DIRECTORY_INHERIT).build());
            AclAccess.set(target, widened);
        } else {
            Files.setPosixFilePermissions(target, PosixFilePermissions.fromString("rwxr-xr-x"));
        }
    }

    /** What a change through a link could alter on its target: the ACL, the mode or the read-only flag. */
    private static Object protectionOf(Path target) throws IOException {
        return switch (kind()) {
            case ACL -> List.of(AclAccess.read(target), Files.getAttribute(target, "dos:readonly", LinkOption.NOFOLLOW_LINKS));
            case POSIX -> PosixFilePermissions.toString(Files.getPosixFilePermissions(target, LinkOption.NOFOLLOW_LINKS));
            case OTHER -> "";
        };
    }

    private static Path link(Path temp, String name, Path target) throws IOException {
        Path link = temp.resolve(name);
        DirectoryLinks.createDirectoryLink(link, target);
        return link;
    }

    private static void assertRefusedAndTargetUnchanged(Path target, ThrowingCallable... changes) throws IOException {
        Object before = protectionOf(target);
        for (ThrowingCallable change : changes) {
            assertThatThrownBy(change).isInstanceOf(FileSystemException.class);
        }
        assertThat(protectionOf(target)).isEqualTo(before);
    }

    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1398")
    @DisplayName("apply, makeReadOnly and makeWritable refuse a link to a folder (and a dangling one) and change nothing behind it")
    void theModesRefuseALink(@TempDir Path temp) throws IOException {
        Path target = Files.createDirectory(temp.resolve("target"));
        openToEveryone(target);
        Path link = link(temp, "link", target);
        Set<PosixFilePermission> privateMode = PosixFilePermissions.fromString(FileModes.PRIVATE);

        List<ThrowingCallable> changes = new ArrayList<>(List.of(() -> FileModes.makeReadOnly(link), () -> FileModes.makeWritable(link)));
        if (kind() == FileKind.POSIX) {
            changes.add(() -> FileModes.apply(link, FileModes.PRIVATE));
            changes.add(() -> FileModes.apply(link, privateMode));
            Path dangling = Files.createSymbolicLink(temp.resolve("dangling"), temp.resolve("missing"));
            changes.add(() -> FileModes.apply(dangling, FileModes.PRIVATE));
            changes.add(() -> FileModes.makeReadOnly(dangling));
        }
        assertRefusedAndTargetUnchanged(target, changes.toArray(ThrowingCallable[]::new));
    }

    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1399")
    @DisplayName("openExposure and settle refuse a link to an open folder, which stays open: the protection never settles a target")
    void theProtectionRefusesALink(@TempDir Path temp) throws IOException {
        Path target = Files.createDirectory(temp.resolve("real-dir"));
        openToEveryone(target);
        Path link = link(temp, "linked-dir", target);
        FileProtection protection = kind() == FileKind.ACL ? new FileProtection.Acl(ProcessAccount.principal(HOST))
                : new FileProtection.Posix();

        assertRefusedAndTargetUnchanged(target, () -> protection.openExposure(link), () -> protection.settle(link, true));
        assertThat(protection.openExposure(target)).isPresent();
    }

    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1400")
    @DisplayName("the ACL and POSIX access of a folder of a host refuse a link: read, set or give, and restore")
    void theHostAccessRefusesALink(@TempDir Path temp) throws IOException {
        Path target = Files.createDirectory(temp.resolve("real-folder"));
        Path link = link(temp, "junction-folder", target);
        UserPrincipal owner = Files.getOwner(target);

        if (kind() == FileKind.ACL) {
            List<AclEntry> before = AclAccess.read(target);
            assertRefusedAndTargetUnchanged(target, () -> AclAccess.read(link),
                    () -> AclAccess.set(link, ServicePrincipalAcl.ownerOnly(owner, true)), () -> AclAccess.restore(link, before));
        } else {
            PosixAccess.State before = PosixAccess.read(target);
            assertRefusedAndTargetUnchanged(target, () -> PosixAccess.read(link),
                    () -> PosixAccess.give(link, FileModes.PRIVATE_DIRECTORY, null, null), () -> PosixAccess.restore(link, before));
        }
    }

    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1401")
    @DisplayName("a private folder is never made through a link: refused before the ACL is looked up, and the target stays open")
    void thePrivateFolderRefusesALink(@TempDir Path temp) throws IOException {
        Path target = Files.createDirectory(temp.resolve("real-target"));
        openToEveryone(target);
        Path link = link(temp, "linked-folder", target);
        AtomicInteger asked = new AtomicInteger();
        PrivateFolder.AclEntries acl = _ -> {
            asked.incrementAndGet();
            return ServicePrincipalAcl.ownerOnly(Files.getOwner(temp), true);
        };

        assertRefusedAndTargetUnchanged(target, () -> PrivateFolder.ensure(link, acl));
        assertThat(asked).hasValue(0);
    }

    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1402")
    @DisplayName("temporary paths made in a folder open to every account are still private, and a link to that folder is refused")
    void temporaryPathsInAnOpenFolder(@TempDir Path temp) throws IOException {
        Path open = Files.createDirectory(temp.resolve("open-parent"));
        openToEveryone(open);
        Path link = link(temp, "linked-parent", open);
        FileProtection protection = kind() == FileKind.ACL ? new FileProtection.Acl(ProcessAccount.principal(HOST))
                : new FileProtection.Posix();

        assertThat(protection.openExposure(PrivateTemp.file(open, "temp-", ".tmp"))).isEmpty();
        assertThat(protection.openExposure(PrivateTemp.directory(open, "temp-dir"))).isEmpty();
        try (var listing = Files.list(open)) {
            assertThat(listing).hasSize(2);
        }
        assertRefusedAndTargetUnchanged(open, () -> PrivateTemp.file(link, "bad-", ".tmp"), () -> PrivateTemp.directory(link, "bad-dir"));
        try (var listing = Files.list(open)) {
            assertThat(listing).as("nothing was made through the link").hasSize(2);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1678")
    @Test
    @DisplayName("a default temporary folder that the host names through a link is used by its real path, which goes through no link, so "
            + "that further temporary paths can be made in the new folder")
    void aDefaultTemporaryFolderNamedThroughALink(@TempDir Path temp) throws IOException {
        Path target = Files.createDirectory(temp.resolve("real-tmp"));
        Path linked = link(temp, "linked-tmp", target);

        Path created = PrivateTemp.directoryInDefault(linked, "work-");

        assertThat(created).isEmptyDirectory().hasParent(target.toRealPath());
        assertThat(PrivateTemp.file(created, "out-", ".txt")).isEmptyFile();
    }

    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1403")
    @DisplayName("a new temporary folder whose parent is a link is refused, and the entry of the same name behind the link stays: it need "
            + "not be the folder that was made")
    void aTemporaryFolderBehindALinkIsRefused(@TempDir Path temp) throws IOException {
        Path target = Files.createDirectory(temp.resolve("real-tmp"));
        Path linked = link(temp, "linked-tmp", target);
        Path created = Files.createDirectory(linked.resolve("child-temp"));

        assertThatThrownBy(() -> PrivateTemp.verifyDefaultParent(created)).isInstanceOf(FileSystemException.class);
        assertThat(target.resolve("child-temp")).isDirectory();
    }
}
