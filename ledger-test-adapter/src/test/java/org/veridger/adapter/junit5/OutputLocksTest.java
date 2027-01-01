// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.adapter.junit5;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatIOException;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.testing.DirectoryLinks;

/** A run whose lock file cannot be opened is refused, before anything of an output is cleared. */
@VeridgerKind("UNIT")
class OutputLocksTest {

    @TempDir
    Path tmp;

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-NEWD01")
    @Test
    @DisplayName("A folder in the place of the lock file refuses the run, which leaves its outputs and holds none")
    void aFolderAtTheLockRefuses() throws IOException {
        Path results = Files.writeString(tmp.resolve("results.ndjson"), "of the run before");
        Files.createDirectory(tmp.resolve("results.ndjson.lock"));

        assertRefused(results);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-NEWD02")
    @Test
    @DisplayName("A link or a junction in the place of the lock file refuses the run, which leaves its outputs and holds none")
    void aLinkAtTheLockRefuses() throws IOException {
        Path results = Files.writeString(tmp.resolve("results.ndjson"), "of the run before");
        Path elsewhere = Files.createDirectory(tmp.resolve("elsewhere"));
        DirectoryLinks.createDirectoryLink(tmp.resolve("results.ndjson.lock"), elsewhere);

        assertRefused(results);
        assertThat(elsewhere).isEmptyDirectory();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-NEWD03")
    @Test
    @DisplayName("A lock file that the run may not write refuses the run, which leaves its outputs and holds none")
    void aReadOnlyLockRefuses() throws IOException {
        Path results = Files.writeString(tmp.resolve("results.ndjson"), "of the run before");
        Path lock = Files.createFile(tmp.resolve("results.ndjson.lock"));
        assertThat(lock.toFile().setWritable(false)).isTrue();
        try {
            // an account that writes everything would make this test say nothing, so it is skipped for one
            assumeFalse(Files.isWritable(lock), "this account writes the file whatever its permissions say");

            assertRefused(results);
        } finally {
            assertThat(lock.toFile().setWritable(true)).isTrue();
        }
    }

    /**
     * The join, which holds its outputs before it clears them, refuses {@code results} and leaves it; the output that was
     * held first is free again.
     */
    private void assertRefused(Path results) throws IOException {
        Path manifest = tmp.resolve("manifest.ndjson");

        assertThatIOException().isThrownBy(() -> VeridgerRunParts.join(List.of(tmp), manifest, results,
                VeridgerTestExecutionListener.DEFAULT_TOOL_NAME))
                .withMessageContaining(results.toString()).withMessageContaining("cannot be kept from other runs");

        assertThat(results).hasContent("of the run before");
        assertThatCode(() -> OutputLocks.hold(manifest.toString()).close()).doesNotThrowAnyException();
    }
}
