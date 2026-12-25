// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool;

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

@VeridgerKind("UNIT")
class TemporaryFileTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6241")
    @Test
    @DisplayName("TemporaryFile deletes the file on close unless moved() was called, and preserves primary failures with cleanup errors suppressed")
    void deletesUnlessMovedAndPreservesPrimaryException(@TempDir Path temp) throws IOException {
        Path abandoned = Files.createTempFile(temp, "abandoned-", ".tmp");
        try (TemporaryFile guard = new TemporaryFile(abandoned)) {
            assertThat(guard.path()).isEqualTo(abandoned);
        }
        assertThat(abandoned).doesNotExist();

        Path kept = Files.createTempFile(temp, "kept-", ".tmp");
        try (TemporaryFile guard = new TemporaryFile(kept)) {
            guard.moved();
        }
        assertThat(kept).exists();

        Path failed = Files.createTempFile(temp, "failed-", ".tmp");
        IOException primary = new IOException("primary write failure");
        IOException cleanup = new IOException("cleanup delete failure");
        assertThatThrownBy(() -> {
            try (TemporaryFile guard = new TemporaryFile(failed, p -> {
                Files.deleteIfExists(p);
                throw cleanup;
            })) {
                assertThat(guard.path()).isEqualTo(failed);
                throw primary;
            }
        }).isSameAs(primary)
                .satisfies(thrown -> assertThat(thrown.getSuppressed()).containsExactly(cleanup));
        assertThat(failed).doesNotExist();
    }
}
