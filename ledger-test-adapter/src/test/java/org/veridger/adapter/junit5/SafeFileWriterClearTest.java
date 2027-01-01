// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.adapter.junit5;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import java.io.ByteArrayInputStream;
import java.io.Closeable;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AccessDeniedException;
import java.nio.file.DirectoryStream;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SecureDirectoryStream;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.PosixFilePermission;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.testformat.IngestFormatException;
import org.veridger.testformat.IngestProblem;
import org.veridger.testformat.TestNdjsonReader;

/** A stale output of an earlier run never survives a clearing as a file the server would take. */
@VeridgerKind("UNIT")
class SafeFileWriterClearTest {

    private static final String STALE = """
            {"format_version":3,"kind":"header","tool":"stale","suite":"backend"}
            {"format_version":3,"kind":"result","case_id":"SHOP-TC-UNIT-0001","outcome":"PASS"}
            """;

    @TempDir
    Path tmp;

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7276")
    @Test
    @DisplayName("A stale output is deleted")
    void aStaleOutputIsDeleted() throws IOException {
        Path stale = Files.writeString(tmp.resolve("results.ndjson"), STALE, StandardCharsets.UTF_8);

        SafeFileWriter.clearStaleOutput(stale.toString());

        assertThat(stale).doesNotExist();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7277")
    @Test
    @DisplayName("A stale output that cannot be deleted is emptied, which leaves a file the server refuses for its missing header")
    void anUndeletableStaleOutputIsEmptied() throws IOException {
        Path stale = Files.writeString(tmp.resolve("results.ndjson"), STALE, StandardCharsets.UTF_8);

        SafeFileWriter.clearStaleOutput(stale.toString(), (path, _) -> {
            throw new AccessDeniedException(path.toString());
        });

        assertThat(stale).isEmptyFile();
        assertThatThrownBy(() -> TestNdjsonReader.read(new ByteArrayInputStream(Files.readAllBytes(stale)), _ -> { }))
                .isInstanceOfSatisfying(IngestFormatException.class,
                        refused -> assertThat(refused.problem()).isEqualTo(IngestProblem.NO_HEADER));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7278")
    @Test
    @DisplayName("An output that can be neither deleted nor emptied fails with both reasons")
    void anOutputThatCannotBeClearedFails() throws IOException {
        Path folder = Files.createDirectory(tmp.resolve("gone"));
        Path stale = Files.writeString(folder.resolve("results.ndjson"), STALE, StandardCharsets.UTF_8);

        assertThatThrownBy(() -> SafeFileWriter.clearStaleOutput(stale.toString(), (path, _) -> {
            Files.delete(path);
            Files.createDirectory(path);
            throw new AccessDeniedException(path.toString());
        })).isInstanceOf(AccessDeniedException.class)
                .satisfies(failure -> assertThat(failure.getSuppressed()).isNotEmpty());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7279")
    @Test
    @DisplayName("A missing output and a directory in its place are left as they are")
    void nothingToClear() throws IOException {
        SafeFileWriter.clearStaleOutput(tmp.resolve("missing.ndjson").toString());
        Path folder = Files.createDirectory(tmp.resolve("folder.ndjson"));

        SafeFileWriter.clearStaleOutput(folder.toString());

        assertThat(folder).isDirectory();
        assertThat(tmp.resolve("missing.ndjson")).doesNotExist();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8814")
    @Test
    @DisplayName("A folder that takes the place of the output folder after the checks keeps its file")
    void aFolderSwappedInKeepsItsFile() throws IOException {
        Path folder = Files.createDirectory(tmp.resolve("out"));
        Path stale = Files.writeString(folder.resolve("results.ndjson"), STALE, StandardCharsets.UTF_8);
        Path other = Files.createDirectory(tmp.resolve("other"));
        Files.writeString(other.resolve("results.ndjson"), "theirs", StandardCharsets.UTF_8);
        Path aside = tmp.resolve("aside");

        SafeFileWriter.clearStaleOutput(stale.toString(), (_, removal) -> {
            swap(folder, aside, other);
            removal.run();
        });

        Path theirs = Files.exists(aside) ? folder : other;
        Path ours = Files.exists(aside) ? aside : folder;
        assertThat(theirs.resolve("results.ndjson")).hasContent("theirs");
        assertThat(ours.resolve("results.ndjson")).doesNotExist();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8815")
    @Test
    @DisplayName("A stale output that cannot be read is removed only where the removal stays in its folder")
    void anUnreadableFileIsRemovedOnlyWithinItsFolder() throws IOException {
        Path folder = Files.createDirectory(tmp.resolve("out"));
        Path stale = Files.writeString(folder.resolve("results.ndjson"), STALE, StandardCharsets.UTF_8);
        boolean removesWithin;
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(folder)) {
            removesWithin = stream instanceof SecureDirectoryStream<Path>;
        }
        Closeable readable = forbidReading(stale);
        Throwable refusal;
        try (readable) {
            // an account that reads everything would make this test say nothing, so it is skipped for one
            assumeFalse(Files.isReadable(stale), "this account reads the file whatever its permissions say");
            refusal = catchThrowable(() -> SafeFileWriter.clearStaleOutput(stale.toString()));
        }

        if (removesWithin) {
            assertThat(refusal).isNull();
            assertThat(stale).doesNotExist();
        } else {
            assertThat(refusal).isInstanceOf(AccessDeniedException.class);
            assertThat(stale).hasContent(STALE);
        }
    }

    /** Takes the right to read {@code file}, by its access list or its mode; closing gives it back to a file still there. */
    private static Closeable forbidReading(Path file) throws IOException {
        if (Files.getFileStore(file).supportsFileAttributeView(AclFileAttributeView.class)) {
            AclFileAttributeView acl = Files.getFileAttributeView(file, AclFileAttributeView.class);
            List<AclEntry> before = acl.getAcl();
            List<AclEntry> denied = new ArrayList<>(before);
            denied.addFirst(AclEntry.newBuilder().setType(AclEntryType.DENY)
                    .setPrincipal(file.getFileSystem().getUserPrincipalLookupService()
                            .lookupPrincipalByName(System.getProperty("user.name")))
                    .setPermissions(AclEntryPermission.READ_DATA).build());
            acl.setAcl(denied);
            return () -> {
                if (Files.exists(file)) {
                    acl.setAcl(before);
                }
            };
        }
        Set<PosixFilePermission> before = Files.getPosixFilePermissions(file);
        Files.setPosixFilePermissions(file, Set.of());
        return () -> {
            if (Files.exists(file)) {
                Files.setPosixFilePermissions(file, before);
            }
        };
    }

    /** Puts {@code other} where {@code folder} stands, unless the system refuses to move a folder that is in use. */
    private static void swap(Path folder, Path aside, Path other) throws IOException {
        try {
            Files.move(folder, aside);
        } catch (FileSystemException inUse) {
            assertThat(folder).isDirectory();
            return;
        }
        Files.move(other, folder);
    }
}
