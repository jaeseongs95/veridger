// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.docs;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/**
 * FUP-1X-01 and FUP-1X-02: the 1.x implementation (shell and Node programs, web files, DBHub settings, SQL files) is no longer
 * in the tree, and the client folders hold no script. The repository root is the one DocsTest reads.
 */
@VeridgerKind("UNIT")
class LegacyRemovalTest {

    private static final Pattern SCRIPT_FILE = Pattern.compile("(?i).*\\.(mjs|cjs|js|sh|cmd|ps1|py)$");

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6149")
    @ParameterizedTest
    @ValueSource(strings = { "bin", "web", "mcp", "sql", "tests" })
    @DisplayName("FUP-1X-01 none of the five directories of the 1.x implementation is in the tree")
    void theOneXDirectoriesAreGone(String path) {
        assertThat(Repository.exists(path)).as(path).isFalse();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6150")
    @Test
    @DisplayName("FUP-1X-02 there is no script below clients/")
    void noClientScripts() throws IOException {
        try (Stream<Path> walk = Files.walk(Repository.resolve("clients"))) {
            assertThat(walk.filter(file -> SCRIPT_FILE.matcher(file.getFileName().toString()).matches())).isEmpty();
        }
    }
}
