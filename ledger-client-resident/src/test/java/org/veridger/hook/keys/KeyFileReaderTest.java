// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook.keys;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.Arrays;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.hook.keys.HostKeyException.Reason;

/**
 * HK-044 (reading part): {@link KeyFileReader} opens the key file once and reads it from that channel; only the kind and
 * the size of the file are judged (a directory, an empty file and a file beyond 16 KiB are refused), never who owns it.
 */
@VeridgerKind("UNIT")
class KeyFileReaderTest {

    private static final KeyFileReader READER = new KeyFileReader();

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2026")
    @Test
    @DisplayName("HK-044 the bytes of a regular key file are read whole")
    void readsTheWholeFile(@TempDir Path folder) throws IOException {
        Path file = folder.resolve("a.key");
        byte[] content = "server=x\nprivate-key=y\npublic-key=z\n".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        Files.write(file, content);
        assertThat(READER.read(file)).isEqualTo(content);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2027")
    @Test
    @DisplayName("HK-044 a file of exactly 16 KiB is read, a file of one byte more is CORRUPT")
    void sizeLimit(@TempDir Path folder) throws IOException {
        byte[] limit = new byte[16 * 1024];
        Arrays.fill(limit, (byte) 'x');
        Path file = folder.resolve("limit.key");
        Files.write(file, limit);
        assertThat(READER.read(file)).hasSize(limit.length);

        Path beyond = folder.resolve("beyond.key");
        Files.write(beyond, new byte[limit.length + 1]);
        assertThatThrownBy(() -> READER.read(beyond)).isInstanceOfSatisfying(HostKeyException.class,
                refused -> assertThat(refused.reason()).isEqualTo(Reason.CORRUPT));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2024")
    @Test
    @DisplayName("HK-044 an empty file is CORRUPT")
    void emptyFile(@TempDir Path folder) throws IOException {
        Path file = Files.createFile(folder.resolve("empty.key"));
        assertThatThrownBy(() -> READER.read(file)).isInstanceOfSatisfying(HostKeyException.class,
                refused -> assertThat(refused.reason()).isEqualTo(Reason.CORRUPT));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2025")
    @Test
    @DisplayName("HK-044 a directory at the place of the key file is NOT_A_REGULAR_FILE")
    void directory(@TempDir Path folder) throws IOException {
        Path directory = Files.createDirectory(folder.resolve("dir.key"));
        assertThatThrownBy(() -> READER.read(directory)).isInstanceOfSatisfying(HostKeyException.class,
                refused -> assertThat(refused.reason()).isEqualTo(Reason.NOT_A_REGULAR_FILE));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2028")
    @Test
    @DisplayName("HK-044 a file that is not there is the I/O failure of the open, not a judgement of the key")
    void missingFile(@TempDir Path folder) {
        assertThatThrownBy(() -> READER.read(folder.resolve("missing.key"))).isInstanceOf(NoSuchFileException.class);
    }
}
