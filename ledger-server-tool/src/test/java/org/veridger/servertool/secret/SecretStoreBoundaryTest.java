// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.secret;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.files.ServiceRole;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.commandline.ErrorCode;
import org.veridger.commandline.FailureException;
import org.veridger.commandline.ProcessUser;
import org.veridger.commandline.SystemProcessUser;
import org.veridger.commandline.testing.SwappedFile;
import org.veridger.files.FileKind;
import org.veridger.servertool.ServerErrorCode;
import org.veridger.testing.BroadAccess;

/** Cross-platform boundary, multi-segment hierarchy, encoding, and I/O failure tests for {@link SecretStore}. */
@VeridgerKind("UNIT")
class SecretStoreBoundaryTest {

    private static final SecretName NAME = new SecretName("ledger.jdbc.password");

    @TempDir
    Path tmp;

    private static List<String> names(Path directory) throws IOException {
        try (Stream<Path> entries = Files.list(directory)) {
            return entries.map(path -> path.getFileName().toString()).sorted().toList();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6401")
    @Test
    @DisplayName("store and check succeed when floor is null and wrap missing parent as IO_FAILED")
    void storeAndCheckWithNullFloor() throws IOException {
        assumeTrue(BroadAccess.supported(tmp), "requires POSIX or ACL file system");
        Path standalone = tmp.resolve("standalone-secrets");
        SecretStore withoutFloor = new SecretStore(standalone, null, SystemProcessUser.create(), Set.of(ServiceRole.MCP, ServiceRole.ADMIN));

        assertThatCode(() -> withoutFloor.check(NAME)).doesNotThrowAnyException();
        assertThat(withoutFloor.exists(NAME)).isFalse();
        Path stored = withoutFloor.store(NAME, "standalone-secret".toCharArray());

        assertThat(stored).isEqualTo(standalone.resolve(NAME.value()));
        assertThat(withoutFloor.exists(NAME)).isTrue();
        assertThat(String.valueOf(withoutFloor.load(NAME))).isEqualTo("standalone-secret");
        assertThat(names(standalone)).containsExactly(NAME.value());

        Path missingParentDir = tmp.resolve("does-not-exist").resolve("secrets");
        SecretStore orphaned = new SecretStore(missingParentDir, null, SystemProcessUser.create(), Set.of(ServiceRole.MCP, ServiceRole.ADMIN));
        assertThatThrownBy(() -> orphaned.store(NAME, "value".toCharArray()))
                .isInstanceOfSatisfying(FailureException.class, failure -> {
                    assertThat(failure.code()).isEqualTo(ErrorCode.IO_FAILED);
                    assertThat(failure.arguments()).containsExactly(missingParentDir.toString(),
                            "NoSuchFileException");
                });
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6402")
    @Test
    @DisplayName("multi-segment store creates intermediate folders and rejects non-directory floor or intermediate files")
    void multiSegmentDirectoryBelowFloorValidation() throws IOException {
        assumeTrue(BroadAccess.supported(tmp), "requires POSIX or ACL file system");
        Path floor = Files.createDirectory(tmp.resolve("etc"));
        Path mcpDir = floor.resolve("secrets").resolve("mcp");
        SecretStore mcpStore = new SecretStore(mcpDir, floor, SystemProcessUser.create(), Set.of(ServiceRole.MCP, ServiceRole.ADMIN));

        assertThatCode(() -> mcpStore.check(NAME)).doesNotThrowAnyException();
        Path mcpFile = mcpStore.store(NAME, "mcp-secret".toCharArray());
        assertThat(Files.readString(mcpFile)).isEqualTo("mcp-secret");

        // Intermediate "secrets" folder already exists; creating sibling "admin" skips existing segment
        Path adminDir = floor.resolve("secrets").resolve("admin");
        SecretStore adminStore = new SecretStore(adminDir, floor, SystemProcessUser.create(), Set.of(ServiceRole.MCP, ServiceRole.ADMIN));
        assertThatCode(() -> adminStore.check(NAME)).doesNotThrowAnyException();
        Path adminFile = adminStore.store(NAME, "admin-secret".toCharArray());
        assertThat(Files.readString(adminFile)).isEqualTo("admin-secret");
        assertThat(names(floor.resolve("secrets"))).containsExactly("admin", "mcp");

        // A regular file in place of an intermediate segment is rejected with UNEXPECTED_FILE_TYPE
        Path fileSegment = Files.writeString(floor.resolve("blocked"), "not a directory");
        SecretStore blockedStore = new SecretStore(fileSegment.resolve("child"), floor, SystemProcessUser.create(), Set.of(ServiceRole.MCP, ServiceRole.ADMIN));
        assertThatThrownBy(() -> blockedStore.check(NAME))
                .isInstanceOfSatisfying(FailureException.class, failure -> {
                    assertThat(failure.code()).isEqualTo(ErrorCode.UNEXPECTED_FILE_TYPE);
                    assertThat(failure.arguments()).containsExactly(fileSegment.toString());
                });
        assertThatThrownBy(() -> blockedStore.exists(NAME))
                .isInstanceOfSatisfying(FailureException.class,
                        failure -> assertThat(failure.code()).isEqualTo(ErrorCode.UNEXPECTED_FILE_TYPE));
        assertThatThrownBy(() -> blockedStore.store(NAME, "v".toCharArray()))
                .isInstanceOfSatisfying(FailureException.class, failure -> {
                    assertThat(failure.code()).isEqualTo(ErrorCode.UNEXPECTED_FILE_TYPE);
                    assertThat(failure.arguments()).containsExactly(fileSegment.toString());
                });
        assertThat(fileSegment).hasContent("not a directory");

        // A regular file in place of the floor itself is rejected with PARENT_MISSING
        Path floorFile = Files.writeString(tmp.resolve("floor-file"), "not a directory");
        SecretStore fileFloorStore = new SecretStore(floorFile.resolve("secrets"), floorFile, SystemProcessUser.create(), Set.of(ServiceRole.MCP, ServiceRole.ADMIN));
        assertThatThrownBy(() -> fileFloorStore.check(NAME))
                .isInstanceOfSatisfying(FailureException.class, failure -> {
                    assertThat(failure.code()).isEqualTo(ServerErrorCode.PARENT_MISSING);
                    assertThat(failure.arguments()).containsExactly(floorFile.toString());
                });
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6403")
    @Test
    @DisplayName("store rejects unpaired surrogates and load rejects invalid utf8 and missing directories or files")
    void encodingAndMissingFileFailures() throws IOException {
        assumeTrue(BroadAccess.supported(tmp), "requires POSIX or ACL file system");
        Path directory = tmp.resolve("secrets");
        SecretStore store = new SecretStore(directory, tmp, SystemProcessUser.create(), Set.of(ServiceRole.MCP, ServiceRole.ADMIN));

        // load when directory itself does not exist
        assertThatThrownBy(() -> store.load(NAME))
                .isInstanceOfSatisfying(FailureException.class, failure -> {
                    assertThat(failure.code()).isEqualTo(ErrorCode.IO_FAILED);
                    assertThat(failure.arguments()).containsExactly(directory.toString(), "NoSuchFileException");
                });

        Path file = store.store(NAME, "original-value".toCharArray());

        // store rejects unpaired surrogate without modifying existing file or leaving temp files
        assertThatThrownBy(() -> store.store(NAME, new char[] {'a', '\ud800', 'b'}))
                .isInstanceOfSatisfying(FailureException.class,
                        failure -> assertThat(failure.code()).isEqualTo(ErrorCode.INVALID_ENCODING));
        assertThat(Files.readString(file)).isEqualTo("original-value");
        assertThat(names(directory)).containsExactly(NAME.value());

        // load rejects missing secret file inside an existing directory
        SecretName absent = new SecretName("ledger.mcp.token");
        assertThatThrownBy(() -> store.load(absent))
                .isInstanceOfSatisfying(FailureException.class, failure -> {
                    assertThat(failure.code()).isEqualTo(ErrorCode.IO_FAILED);
                    assertThat(failure.arguments()).containsExactly(directory.toString(), "NoSuchFileException");
                });

        // load rejects malformed UTF-8 bytes
        Files.write(file, new byte[] {(byte) 0xFF, (byte) 0xFE, (byte) 0x80});
        assertThatThrownBy(() -> store.load(NAME))
                .isInstanceOfSatisfying(FailureException.class,
                        failure -> assertThat(failure.code()).isEqualTo(ErrorCode.INVALID_ENCODING));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7533")
    @Test
    @DisplayName("another file that takes the path of a new secret before it gets the name is never stored")
    void aSwappedSecretIsNeverStored() throws IOException {
        assumeTrue(BroadAccess.supported(tmp), "requires POSIX or ACL file system");
        Path directory = Files.createDirectory(tmp.resolve("secrets"));
        SwappedFile.assertNeverInstalled(directory,
                folder -> new SecretStore(folder, null, SystemProcessUser.create(), Set.of(ServiceRole.MCP, ServiceRole.ADMIN)).store(NAME, "value".toCharArray()),
                () -> assertThat(directory.resolve(NAME.value())).hasContent("value"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6404")
    @Test
    @DisplayName("process user lookup io failure during protection selection wraps as IO_FAILED")
    void protectionSelectionIoFailureWrapsAsIoFailed() throws IOException {
        assumeTrue(FileKind.of(tmp) == FileKind.ACL,
                "ACL file system invokes ProcessUser during protection selection");
        Path directory = tmp.resolve("secrets");
        ProcessUser failingUser = _ -> {
            throw new IOException("user lookup failed");
        };
        SecretStore store = new SecretStore(directory, tmp, failingUser, Set.of(ServiceRole.MCP, ServiceRole.ADMIN));

        assertThatThrownBy(() -> store.check(NAME))
                .isInstanceOfSatisfying(FailureException.class, failure -> {
                    assertThat(failure.code()).isEqualTo(ErrorCode.IO_FAILED);
                    assertThat(failure.arguments()).containsExactly(directory.toString(), "IOException");
                });
        assertThatThrownBy(() -> store.store(NAME, "value".toCharArray()))
                .isInstanceOfSatisfying(FailureException.class, failure -> {
                    assertThat(failure.code()).isEqualTo(ErrorCode.IO_FAILED);
                    assertThat(failure.arguments()).containsExactly(directory.toString(), "IOException");
                });
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8106")
    @Test
    @DisplayName("no more is read of the file of a secret than a secret can have: a larger file is refused with its name")
    void aFileFarLargerThanASecretIsRefused() throws IOException {
        assumeTrue(BroadAccess.supported(tmp), "requires POSIX or ACL file system");
        SecretStore store = new SecretStore(tmp.resolve("secrets"), tmp, SystemProcessUser.create(), Set.of(ServiceRole.MCP, ServiceRole.ADMIN));
        Path file = store.store(NAME, "value".toCharArray());

        Files.writeString(file, "x".repeat(SecretStore.MAX_BYTES));
        assertThat(store.load(NAME)).hasSize(SecretStore.MAX_BYTES);

        Files.writeString(file, "x".repeat(SecretStore.MAX_BYTES + 1));
        assertThatThrownBy(() -> store.load(NAME)).isInstanceOfSatisfying(FailureException.class, failure -> {
            assertThat(failure.code()).isEqualTo(ErrorCode.IO_FAILED);
            assertThat(failure.arguments()).containsExactly(file.toString(), "larger than 65536 bytes");
        });
    }
}
