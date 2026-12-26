// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.files;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.veridger.files.FilesFixtures.OWNER;

import java.io.IOException;
import java.nio.file.FileSystemException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.AclEntry;
import java.util.List;
import java.util.stream.IntStream;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.jspecify.annotations.Nullable;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.testing.DirectoryLinks;
import org.veridger.testing.files.FaultFileSystem.Operation;
import org.veridger.testing.files.FaultFileSystem;
import org.veridger.testing.files.InMemoryFileSystem.Node;
import org.veridger.testing.files.InMemoryFileSystem;

/** The link checks of the module: a symbolic link or a reparse point is refused by every read and change, never followed. */
@VeridgerKind("UNIT")
class PathGuardsTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5926")
    @Test
    @DisplayName("requireNotLink gives the attributes of a plain path and refuses a link or a reparse point; readPlainIfPresent is empty "
            + "for a missing path; requirePlainDirectory gives the attributes of a folder and refuses a file")
    void theThreeChecks() throws IOException {
        try (InMemoryFileSystem files = new InMemoryFileSystem(InMemoryFileSystem.POSIX)) {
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
    }

    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2281")
    @DisplayName("requireNoLinkAncestors passes a root, missing folders and a path without a root, and refuses a file, a link or a "
            + "reparse point above the path")
    void theFoldersAboveAPath(@TempDir Path temp) throws IOException {
        Path file = Files.writeString(temp.resolve("plain-file"), "data");
        try (InMemoryFileSystem files = new InMemoryFileSystem(InMemoryFileSystem.POSIX);
                InMemoryFileSystem relative = new InMemoryFileSystem(InMemoryFileSystem.POSIX).withRelativePathsAsTheyAre()) {
            files.add(files.path("/"), true);
            files.add(files.path("/etc"), true);
            files.add(files.path("/etc/link"), true).link = true;
            files.add(files.path("/etc/junction"), true).other = true;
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
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7207")
    @Test
    @DisplayName("userPath is the one check of a path a person gives: blank, NUL, UNC and device paths in any mix of separators, "
            + "drive-relative paths and device names in any segment are refused; other paths come back absolute and normalized")
    void userPathIsTheOneCheckOfAGivenPath(@TempDir Path temp) {
        for (@Nullable String refused : new @Nullable String[] {null, "", "   ", "a\0b", "\\\\host\\share\\x", "//host/share/x", "\\/host/share",
                "/\\host/share", " \\\\?\\C:\\x", "\\\\.\\pipe\\x", "C:", "c:foo", "x/NUL", "NUL .ndjson", "con.txt",
                "dir/LPT9   ", "a\\COM1.log", "CONIN$", "out/conout$.txt", "COM¹", "lpt³.log", "NUL:stream",
                "nul.", "x/AUX . log", "report.txt:hidden", "dir:stream/x", "out/file.ndjson:$DATA", "x/C:y", "COM0", "lpt0.txt",
                "\\??\\C:\\x", "/??/UNC/host/share", "\\??", "CLOCK$", "x/clock$.txt", "report\u202Etxt.exe", "\u2066a/b",
                "a\u200F", "\u061Cx", " x", "x\n"}) {
            assertThatThrownBy(() -> PathGuards.userPath(refused)).as("%s", refused)
                    .isInstanceOf(java.nio.file.InvalidPathException.class);
            assertThatThrownBy(() -> PathGuards.requireSafeText(refused)).as("%s", refused)
                    .isInstanceOf(java.nio.file.InvalidPathException.class);
        }
        // the text of a pattern is no path of every host, and is checked by the same rule
        for (String refused : new String[] {"C:*.xml", "\\/*.xml", "//*.xml", "foo/*.xml:stream", "foo/CON:*.xml", "foo/NUL .*.xml"}) {
            assertThatThrownBy(() -> PathGuards.requireSafeText(refused)).as(refused)
                    .isInstanceOf(java.nio.file.InvalidPathException.class);
        }
        assertThat(PathGuards.requireSafeText("C:/reports/**/TEST-*.xml")).isEqualTo("C:/reports/**/TEST-*.xml");
        Path plain = temp.resolve("sub").resolve("..").resolve("out.ndjson");
        assertThat(PathGuards.userPath(plain.toString())).isEqualTo(temp.resolve("out.ndjson").toAbsolutePath().normalize());
        // a relative path stays relative: the caller knows what it is relative to (a list names files next to itself)
        assertThat(PathGuards.userPath("sub/../evidence.txt")).isEqualTo(Path.of("evidence.txt"));
        assertThat(PathGuards.userPath("CONSOLE.java").getFileName().toString()).isEqualTo("CONSOLE.java");
        assertThat(PathGuards.userPath("COM10.txt").getFileName().toString()).isEqualTo("COM10.txt");
        assertThat(PathGuards.userPath("CONINx").getFileName().toString()).isEqualTo("CONINx");
        assertThat(PathGuards.userPath("C:/abs/out.ndjson").getFileName().toString()).isEqualTo("out.ndjson");
        assertThat(PathGuards.isDriveRelative("C:\\abs")).isFalse();
        assertThat(PathGuards.isDriveRelative("C:/abs")).isFalse();
        assertThat(PathGuards.isDriveRelative("1:foo")).isFalse();
        assertThat(PathGuards.isReservedName("")).isFalse();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7208")
    @Test
    @DisplayName("a path that starts or ends with a control character, a white space or a byte order mark is refused and never cut, "
            + "and the same characters inside a path are left alone; a device name is refused with any text behind its dot")
    void refusesTheSameEdgeCharactersInEveryLanguage() {
        IntStream edges = IntStream.of(0x1680, 0x2028, 0x2029, 0x202F, 0x205F, 0x3000, 0xFEFF);
        edges = IntStream.concat(edges, IntStream.rangeClosed(0x00, 0x20));
        edges = IntStream.concat(edges, IntStream.rangeClosed(0x7F, 0xA0));
        edges = IntStream.concat(edges, IntStream.rangeClosed(0x2000, 0x200A));
        edges.forEach(code -> {
            String edge = Character.toString(code);
            for (String refused : new String[] {edge + "out.ndjson", "out.ndjson" + edge}) {
                assertThatThrownBy(() -> PathGuards.requireSafeText(refused)).as("U+%04X", code)
                        .isInstanceOf(java.nio.file.InvalidPathException.class);
            }
            if (code != 0) {
                assertThat(PathGuards.requireSafeText("a" + edge + "b")).isEqualTo("a" + edge + "b");
            }
        });
        for (String accepted : new String[] {"\u200Bx", "\u180Ex", "..dir/x"}) {
            assertThat(PathGuards.requireSafeText(accepted)).isEqualTo(accepted);
        }
        for (String device : new String[] {"sub/NUL.\na/out.ndjson", "sub/con .a\nb/x"}) {
            assertThatThrownBy(() -> PathGuards.requireSafeText(device)).isInstanceOf(java.nio.file.InvalidPathException.class)
                    .hasMessageContaining("device name");
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7209")
    @Test
    @DisplayName("userPath refuses a .. that steps back over a link, a junction or a file, wherever it stands in the path and with any "
            + "separator, and drops one that steps back over a plain or a missing folder")
    void userPathStepsBackOverPlainFoldersOnly(@TempDir Path temp) throws IOException {
        Path outside = Files.createDirectories(temp.resolve("outside").resolve("deep"));
        Files.writeString(temp.resolve("outside").resolve("secret.txt"), "secret");
        Path base = Files.createDirectories(temp.resolve("base").resolve("plain")).getParent();
        Files.writeString(base.resolve("file.txt"), "x");
        DirectoryLinks.createDirectoryLink(base.resolve("junc"), outside);

        String separator = temp.getFileSystem().getSeparator();
        for (String refused : new String[] {"junc/../secret.txt", "junc/../../outside/secret.txt", "junc/..", "junc/./../file.txt",
                "plain/../junc/../file.txt", "missing/../junc/../file.txt", "file.txt/../plain"}) {
            for (String spelled : new String[] {refused, refused.replace("/", separator), refused.replace("/", "//")}) {
                assertThatThrownBy(() -> PathGuards.userPath(base + separator + spelled)).as(spelled)
                        .isInstanceOf(java.nio.file.InvalidPathException.class).hasMessageContaining("steps back over");
            }
        }
        for (String kept : new String[] {"plain/../file.txt", "missing/deeper/../../file.txt", "plain/./../missing/../file.txt"}) {
            assertThat(PathGuards.userPath(base + separator + kept)).as(kept).isEqualTo(base.resolve("file.txt"));
        }
        assertThatThrownBy(() -> PathGuards.requirePlainStepsBack(base.resolve("junc").resolve("..")))
                .isInstanceOf(PathGuards.LinkException.class).hasMessageContaining("junc");
        assertThat(PathGuards.userPath(base + separator + "junc")).as("a link that stays in the path is left to the next check")
                .isEqualTo(base.resolve("junc"));
        Path root = temp.toAbsolutePath().getRoot();
        assertThat(PathGuards.userPath(root + ".." + separator + "x")).isEqualTo(root.resolve("x"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7210")
    @Test
    @DisplayName("requirePlainDirectories checks every segment from the root: a link, a reparse point or a file anywhere is refused, "
            + "and a missing segment is refused only when the folders have to exist")
    void requirePlainDirectoriesChecksEverySegment() throws IOException {
        try (InMemoryFileSystem files = new InMemoryFileSystem(InMemoryFileSystem.POSIX)) {
            files.add(files.path("/"), true);
            files.add(files.path("/a"), true);
            files.add(files.path("/a/b"), true);
            files.add(files.path("/a/link"), true).link = true;
            files.add(files.path("/a/junction"), true).other = true;
            files.add(files.path("/a/file"), false);

            PathGuards.requirePlainDirectories(files.path("/a/b"), true);
            PathGuards.requirePlainDirectories(files.path("/a/b/new/deeper"), false);
            assertThatThrownBy(() -> PathGuards.requirePlainDirectories(files.path("/a/b/new"), true))
                    .isInstanceOf(NoSuchFileException.class);
            for (String refused : new String[] {"/a/link/x", "/a/junction", "/a/junction/x/y", "/a/file/x", "/a/link/../b",
                    "/a/junction/../b", "/a/b/../link/x", "/a/new/../link/x", "/a/new/../junction/../b"}) {
                assertThatThrownBy(() -> PathGuards.requirePlainDirectories(files.path(refused), false)).as(refused)
                        .isInstanceOf(FileSystemException.class);
            }
            // a step back over a plain folder leads to its parent, and a single dot is no step
            PathGuards.requirePlainDirectories(files.path("/a/b/./../b"), true);
            assertThatThrownBy(() -> PathGuards.requireNoLinkAncestors(files.path("/a/link/../leaf")))
                    .isInstanceOf(FileSystemException.class);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7211")
    @Test
    @DisplayName("readPlainFile gives the bytes of a plain file up to the limit, and refuses a limit below zero, a file over it, a "
            + "folder, a missing file, and a file reached through a link or a junction or a .. that steps back out of one")
    void readPlainFileReadsOnlyThePlainFileItNames(@TempDir Path temp) throws IOException {
        Path file = Files.writeString(temp.resolve("plain.txt"), "abc");
        Path outside = Files.createDirectories(temp.resolve("outside"));
        Files.writeString(outside.resolve("secret.txt"), "secret");
        Path link = temp.resolve("link");
        DirectoryLinks.createDirectoryLink(link, outside);

        assertThat(PathGuards.readPlainFile(file, 3)).isEqualTo("abc".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        assertThatThrownBy(() -> PathGuards.readPlainFile(file, 2)).isInstanceOf(FileSystemException.class)
                .hasMessageContaining("larger than 2 bytes");
        Path empty = Files.createFile(temp.resolve("empty.txt"));
        assertThat(PathGuards.readPlainFile(empty, 0)).isEmpty();
        assertThatThrownBy(() -> PathGuards.readPlainFile(empty, -1)).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("maxBytes must not be negative");
        assertThatThrownBy(() -> PathGuards.readPlainFile(outside, 10)).isInstanceOf(IOException.class);
        assertThatThrownBy(() -> PathGuards.readPlainFile(temp.resolve("missing.txt"), 10))
                .isInstanceOf(NoSuchFileException.class);
        assertThatThrownBy(() -> PathGuards.readPlainFile(link.resolve("secret.txt"), 10)).isInstanceOf(FileSystemException.class);
        assertThatThrownBy(() -> PathGuards.readPlainFile(link, 10)).isInstanceOf(IOException.class);
        assertThatThrownBy(() -> PathGuards.readPlainFile(link.resolve("..").resolve("plain.txt"), 10))
                .isInstanceOf(FileSystemException.class);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8075")
    @Test
    @DisplayName("readPlainFile never gives the bytes of another file: one that takes the path, or whose folder does, between the "
            + "check and the opening is refused")
    void readPlainFileRefusesAFileThatWasSwappedIn(@TempDir Path temp) throws IOException {
        Path file = Files.writeString(temp.resolve("plain.txt"), "mine");
        Path other = Files.writeString(temp.resolve("other.txt"), "foreign");
        FaultFileSystem swapsTheFile = new FaultFileSystem(FileSystems.getDefault())
                .before(Operation.READ, path -> Files.move(other, path, StandardCopyOption.REPLACE_EXISTING));
        Path folder = Files.createDirectory(temp.resolve("folder"));
        Path below = Files.writeString(folder.resolve("plain.txt"), "mine");
        Path otherFolder = Files.createDirectory(temp.resolve("other-folder"));
        Files.writeString(otherFolder.resolve("plain.txt"), "foreign");
        FaultFileSystem swapsTheFolder = new FaultFileSystem(FileSystems.getDefault()).before(Operation.READ, _ -> {
            Files.move(folder, temp.resolve("moved-away"));
            Files.move(otherFolder, folder);
        });

        for (Path swapped : new Path[] {swapsTheFile.wrap(file), swapsTheFolder.wrap(below)}) {
            assertThatThrownBy(() -> PathGuards.readPlainFile(swapped, 10)).isInstanceOf(FileSystemException.class)
                    .hasMessageContaining("changed while it was opened");
            assertThat(FaultFileSystem.real(swapped)).as("the file was swapped").hasContent("foreign");
        }
    }

    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2292")
    @DisplayName("every reader and changer of the module refuses a reparse point and changes nothing: the ACL access, the ACL protection, "
            + "the private folder, the POSIX access and protection and the modes; a file system that lists a view it does not hand "
            + "out is an IOException")
    void everyOperationRefusesAReparsePoint() {
        try (InMemoryFileSystem acl = new InMemoryFileSystem(InMemoryFileSystem.ACL);
                InMemoryFileSystem posix = new InMemoryFileSystem(InMemoryFileSystem.POSIX);
                InMemoryFileSystem noAclView = new InMemoryFileSystem(InMemoryFileSystem.ACL).withoutView("acl")) {
            List<AclEntry> entries = new FileProtection.Acl(OWNER).entries(true);
            FileProtection.Acl protection = new FileProtection.Acl(OWNER);
            Path aclJunction = acl.path("C:/junction");
            Node aclNode = acl.add(aclJunction, true);
            aclNode.other = true;
            Path posixJunction = posix.path("/junction");
            Node posixNode = posix.add(posixJunction, true);
            posixNode.other = true;
            Path plain = noAclView.path("C:/plain");
            noAclView.add(plain, true);

            assertThatThrownBy(() -> AclAccess.read(aclJunction)).isInstanceOf(FileSystemException.class);
            assertThatThrownBy(() -> AclAccess.set(aclJunction, entries)).isInstanceOf(FileSystemException.class);
            assertThatThrownBy(() -> AclAccess.restore(aclJunction, entries)).isInstanceOf(FileSystemException.class);
            assertThatThrownBy(() -> protection.openExposure(aclJunction)).isInstanceOf(FileSystemException.class);
            assertThatThrownBy(() -> protection.settle(aclJunction, true)).isInstanceOf(FileSystemException.class);
            assertThatThrownBy(() -> PrivateFolder.ensure(aclJunction, _ -> entries)).isInstanceOf(FileSystemException.class);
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
}
