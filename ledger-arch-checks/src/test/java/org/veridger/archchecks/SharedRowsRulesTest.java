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

    private static final Pattern TOP_LEVEL_CLASS = Pattern.compile("^(?:public |final |abstract )*class ");

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8849")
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
            boolean inClass = false;
            boolean classAlone = false;
            boolean methodAlone = false;
            int number = 0;
            for (String line : Files.readAllLines(file)) {
                number++;
                String code = line.strip();
                if (code.startsWith("@ResourceLock(")) {
                    boolean alone = !code.endsWith("ResourceAccessMode.READ)");
                    classAlone |= !inClass && alone;
                    methodAlone |= inClass && alone;
                } else if (TOP_LEVEL_CLASS.matcher(line).find()) {
                    inClass = true;
                } else if (line.equals("    }")) {
                    // the end of a member: its lock does not reach the next one
                    methodAlone = false;
                } else if (!code.startsWith("*") && !code.startsWith("/") && !code.startsWith("@")
                        && CLEANUP.matcher(code).find()) {
                    calls++;
                    if (!classAlone && !methodAlone) {
                        unguarded.add(path + ":" + number);
                    }
                }
            }
        }
        assertThat(calls).as("the cleanups of the integration tests were found").isPositive();
        assertThat(unguarded).isEmpty();
    }
}
