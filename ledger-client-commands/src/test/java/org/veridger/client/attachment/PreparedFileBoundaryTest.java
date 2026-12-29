// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.client.attachment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.util.Random;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.client.ClientErrorCode;
import org.veridger.commandline.UsageException;
import org.veridger.domain.rule.TransferLimits;
import org.veridger.domain.value.Sha256;
import org.veridger.testing.files.FaultFileSystem;

/** Boundary, multi-chunk, concurrent-modification, and unreadable-stream tests for {@link PreparedFile}. */
@VeridgerKind("UNIT")
class PreparedFileBoundaryTest {

    private final FaultFileSystem faults = new FaultFileSystem(FileSystems.getDefault());

    @TempDir
    Path tmp;

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6246")
    @Test
    @DisplayName("measures a multi-chunk file and falls back to application/octet-stream for unknown extensions")
    void measuresMultiChunkFileWithUnknownExtension() throws IOException {
        byte[] content = new byte[TransferLimits.CHUNK_BYTES + 17];
        new Random(19).nextBytes(content);
        Path file = Files.write(tmp.resolve("evidence.veridgerunknownext"), content);

        PreparedFile prepared = PreparedFile.of(file, null);

        assertThat(prepared.fileName()).isEqualTo("evidence.veridgerunknownext");
        assertThat(prepared.size()).isEqualTo(content.length);
        assertThat(prepared.sha256()).isEqualTo(Sha256.ofBytes(content).hex());
        assertThat(prepared.mediaType()).isEqualTo("application/octet-stream");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6248")
    @Test
    @DisplayName("rejects a file that cannot be opened for reading, keeping the failure as the cause")
    void rejectsUnreadableInputStreamDuringHashPass() throws IOException {
        Path file = faults.failing(FaultFileSystem.Operation.READ, _ -> true).wrap(written("0123456789"));

        assertThatThrownBy(() -> PreparedFile.measure(file))
                .isInstanceOfSatisfying(UsageException.class, failure -> {
                    assertThat(failure.code()).isEqualTo(ClientErrorCode.ATTACHMENTS_FILE_INVALID);
                    assertThat(failure.arguments()).containsExactly(file.toString(), "IOException");
                    assertThat(failure.getCause()).isInstanceOf(IOException.class).hasMessage("simulated READ failure");
                });
    }

    static Stream<Arguments> changesWhileReading() {
        FaultFileSystem.Meanwhile grows = file -> Files.writeString(file, "67890", StandardOpenOption.APPEND);
        FaultFileSystem.Meanwhile isWrittenAgain = file ->
                Files.setLastModifiedTime(file, FileTime.from(Instant.parse("2020-01-01T00:00:00Z")));
        return Stream.of(Arguments.of("it grows", grows), Arguments.of("it keeps its size and is written again", isWrittenAgain));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6249")
    @ParameterizedTest(name = "{0}")
    @MethodSource("changesWhileReading")
    @DisplayName("rejects a file that another program changes while it is read, whether its size changes or only its modification time")
    void rejectsFileModifiedDuringRead(String change, FaultFileSystem.Meanwhile meanwhile) throws IOException {
        Path file = faults.whileReading(meanwhile).wrap(written("12345"));

        assertRefused(change, file, "changed while being read");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7169")
    @Test
    @DisplayName("a file that takes the place of the measured one before it is opened is refused, though it has the same size")
    void rejectsFileSwappedBeforeTheOpen() throws IOException {
        Path other = written("54321");
        Path file = faults.before(FaultFileSystem.Operation.READ,
                looked -> Files.move(other, looked, StandardCopyOption.REPLACE_EXISTING)).wrap(written("12345"));

        assertRefused("another file of the same size", file, "changed since it was checked");
    }

    private Path written(String content) throws IOException {
        return Files.writeString(Files.createTempFile(tmp.toRealPath(), "content", null), content);
    }

    private static void assertRefused(String change, Path file, String reason) {
        assertThatThrownBy(() -> PreparedFile.measure(file)).as(change)
                .isInstanceOfSatisfying(UsageException.class, failure -> {
                    assertThat(failure.code()).isEqualTo(ClientErrorCode.ATTACHMENTS_FILE_INVALID);
                    assertThat(failure.arguments()).containsExactly(file.toString(), reason);
                });
    }
}
