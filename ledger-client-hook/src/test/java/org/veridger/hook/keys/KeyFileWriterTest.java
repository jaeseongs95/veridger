// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook.keys;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.files.FileProtection;

/**
 * HK-044 (creation part): the key file is created without a race. The loser of the {@code CREATE_NEW} race must never
 * overwrite the file of the winner, so {@link KeyFileWriter} answers {@code false} for a file that is there and leaves
 * its bytes as they are. (The key store reads the winner's file then; see the key store tests.)
 */
@VeridgerKind("UNIT")
class KeyFileWriterTest {

    private static final KeyFileWriter WRITER = new KeyFileWriter(new Protection(new FileProtection.Unprotected()));

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2084")
    @Test
    @DisplayName("HK-044 a file that does not exist is created with the given bytes: the answer is true")
    void createsANewFile(@TempDir Path folder) throws IOException {
        Path file = folder.resolve("new.key");
        byte[] content = {1, 2, 3, 4};
        assertThat(WRITER.createNew(file, content)).isTrue();
        assertThat(Files.readAllBytes(file)).isEqualTo(content);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2086")
    @Test
    @DisplayName("HK-044 a file that already exists (another process won the race) is not touched: the answer is false and its bytes stay")
    void neverOverwritesTheWinner(@TempDir Path folder) throws IOException {
        Path file = folder.resolve("winner.key");
        byte[] winner = {9, 9, 9, 9, 9, 9};
        Files.write(file, winner);
        assertThat(WRITER.createNew(file, new byte[] {1, 2})).isFalse();
        assertThat(Files.readAllBytes(file)).as("the winner's file").isEqualTo(winner);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2085")
    @Test
    @DisplayName("HK-044 two creations of the same file in a row: the first wins, the second is the loser and changes nothing")
    void secondCreationLoses(@TempDir Path folder) throws IOException {
        Path file = folder.resolve("race.key");
        byte[] first = {1, 1, 1};
        assertThat(WRITER.createNew(file, first)).isTrue();
        assertThat(WRITER.createNew(file, new byte[] {2, 2, 2, 2, 2})).isFalse();
        assertThat(Files.readAllBytes(file)).isEqualTo(first);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2082")
    @Test
    @DisplayName("HK-044 a folder that is not there is an I/O failure of the creation (not the lost race): the exception is passed on and nothing is left behind")
    void missingFolderIsAnIoFailure(@TempDir Path folder) {
        Path file = folder.resolve("missing").resolve("a.key");
        assertThatThrownBy(() -> WRITER.createNew(file, new byte[] {1})).isInstanceOf(IOException.class);
        assertThat(folder.resolve("missing")).doesNotExist();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2083")
    @Test
    @DisplayName("HK-044 with the protection of this file system the new file is owner-only before its first byte is written, and the check of the protection agrees")
    void newFileIsOwnerOnly(@TempDir Path folder) throws IOException {
        Protection protection = Protection.of(folder,
                org.veridger.files.ProcessAccount.name().orElse(""));
        Path file = folder.resolve("owner.key");
        assertThat(new KeyFileWriter(protection).createNew(file, new byte[] {7, 7})).isTrue();
        assertThat(Files.readAllBytes(file)).isEqualTo(new byte[] {7, 7});
        protection.requireOwnerOnly(file);
    }
}
