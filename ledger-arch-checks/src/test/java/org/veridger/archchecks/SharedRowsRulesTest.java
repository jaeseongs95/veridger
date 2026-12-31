// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.archchecks;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/**
 * The integration tests of a module share one database and run side by side. A cleanup of stored sign-ins reaches every row of
 * that database, so a test that runs one holds those rows alone ({@code StoredRows} of the test platform).
 */
@VeridgerKind("UNIT")
class SharedRowsRulesTest {

    /** The calls of the product that remove stored OAuth rows or admin sessions whoever they belong to. */
    private static final Pattern CLEANUP = Pattern.compile("pruneExpiredAndRevoked\\(|deleteUnusedDynamic\\w*\\("
            + "|pruneUnusedDcrNow\\(|/oauth/clients/prune-dcr|endConnectionsWithoutRefreshToken\\(|codes\\.pruneExpired\\("
            + "|[Pp]runer(?:\\.class\\))?\\.prune\\(");

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-NEWO01")
    @Test
    @DisplayName("every integration test that runs a cleanup of stored sign-ins holds the rows of the shared database alone")
    void aDatabaseWideCleanupHoldsTheStoredRows() throws IOException {
        List<String> unguarded = new ArrayList<>();
        int calls = 0;
        for (Path file : RepositoryFiles.under(BuildScriptRulesTest.repoRoot(), Set.of("build", ".git", ".gradle", "node_modules"))) {
            String path = file.toString().replace('\\', '/');
            if (!path.contains("/src/integrationTest/java/")) {
                continue;
            }
            boolean alone = false;
            int number = 0;
            for (String line : Files.readAllLines(file)) {
                number++;
                String code = line.strip();
                if (code.startsWith("@ResourceLock(")) {
                    alone = !code.endsWith("ResourceAccessMode.READ)");
                } else if (!code.startsWith("*") && !code.startsWith("/") && !code.startsWith("@")
                        && CLEANUP.matcher(code).find()) {
                    calls++;
                    if (!alone) {
                        unguarded.add(path + ":" + number);
                    }
                }
            }
        }
        assertThat(calls).as("the cleanups of the integration tests were found").isPositive();
        assertThat(unguarded).isEmpty();
    }
}
