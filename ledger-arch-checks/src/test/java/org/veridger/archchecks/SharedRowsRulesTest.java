// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.archchecks;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/**
 * The integration tests of a module share one database and run side by side. A cleanup of stored sign-ins, the revocation of
 * everything and a change of a setting of the whole server reach rows that every test reads, so a test that does one of these
 * holds those rows alone ({@code StoredRows} of the test platform).
 */
@VeridgerKind("UNIT")
class SharedRowsRulesTest {

    private static final String OAUTH = "StoredRows.OAUTH";
    private static final String ADMIN_SESSIONS = "StoredRows.ADMIN_SESSIONS";

    /**
     * The calls of the product, also as its pages, HTTP paths, commands and tables take them, that reach stored OAuth rows or
     * admin sessions whoever they belong to, each with the resources of which its test must hold one.
     */
    private static final Map<Pattern, List<String>> CALLS = Map.of(
            Pattern.compile(
                    // cleanups
                    "deleteUnusedDynamic\\w*\\(|pruneUnusedDcr(?:Now)?\\(|pruneUnusedClients\\(|pruneCodesAndFamilies\\("
                            + "|pruneExpiredOrConsumed\\(|codes\\.pruneExpired\\(|endConnectionsWithoutRefreshToken\\("
                            + "|/oauth/clients/prune-dcr|clearPendingConsents\\(|/oauth/consents/clear"
                            // everything revoked or removed
                            + "|revokeAll(?:Live)?Families\\(|/oauth(?:-grants|/grants)/revoke-all"
                            + "|DELETE FROM oauth_key_request"
                            // the one stored setting and the one token policy of the server
                            + "|new UpdateSettingCommand\\(|\\bupdateSetting\\(|\\.update\\(OAuthOperationalState\\."
                            + "|UPDATE oauth_setting\\b|\"/oauth/settings\"|(?:json|patch)\\([^()]*\"/api/oauth-settings\""
                            + "|\"/oauth/token-policy(?:/reset)?\"|[tT]okenPolicy\\w*\\.(?:update|reset)Policy\\("
                            // the same from the command line of the server
                            + "|\\brun\\((?:[^()]|\\(\\))*\"(?:oauth-grant-revoke\", \"--all|oauth-setting\", \"--state=)"),
            List.of(OAUTH),
            Pattern.compile("(?:[sS]essions(?:\\(\\w*\\))?|\\bservice|\\brepo|AdminSessionService\\.class\\))"
                    + "\\.revokeAll(?:Live)?\\(|/sessions/revoke-all"),
            List.of(ADMIN_SESSIONS),
            // the same words for the cleanup of either kind of row
            Pattern.compile("pruneExpiredAndRevoked\\(|[Pp]runer(?:\\.class\\))?\\.prune\\("),
            List.of(OAUTH, ADMIN_SESSIONS));

    /** What the scan found: the calls, and those of them whose test does not hold the rows alone, as {@code path:line}. */
    private record Scan(int calls, List<String> unguarded) {
    }

    /** A lock that holds its resource alone, until the line that closes the member which it annotates. */
    private record Lock(String annotation, String end) {
    }

    private static Scan scan(Path root) throws IOException {
        List<String> unguarded = new ArrayList<>();
        int calls = 0;
        for (Path file : RepositoryFiles.under(root, Set.of("build", ".git", ".gradle", "node_modules"))) {
            String path = root.relativize(file).toString().replace('\\', '/');
            if (!path.contains("/src/integrationTest/java/")) {
                continue;
            }
            List<Lock> held = new ArrayList<>();
            Iterator<String> rest = Files.readAllLines(file).iterator();
            int number = 0;
            while (rest.hasNext()) {
                String line = rest.next();
                number++;
                String code = line.strip();
                if (code.startsWith("@ResourceLock(")) {
                    StringBuilder annotation = new StringBuilder(code);
                    while (!annotation.toString().endsWith(")") && rest.hasNext()) {
                        annotation.append(' ').append(rest.next().strip());
                        number++;
                    }
                    if (!annotation.toString().endsWith("ResourceAccessMode.READ)")) {
                        // the brace that closes a member stands as far in as the member and its annotations do
                        held.add(new Lock(annotation.toString(), line.substring(0, line.indexOf('@')) + "}"));
                    }
                    continue;
                }
                held.removeIf(lock -> lock.end().equals(line));
                if (code.startsWith("*") || code.startsWith("/") || code.startsWith("@")) {
                    continue;
                }
                for (Map.Entry<Pattern, List<String>> call : CALLS.entrySet()) {
                    if (call.getKey().matcher(code).find()) {
                        calls++;
                        if (held.stream().noneMatch(lock -> call.getValue().stream().anyMatch(lock.annotation()::contains))) {
                            unguarded.add(path + ":" + number);
                        }
                    }
                }
            }
        }
        return new Scan(calls, unguarded.stream().distinct().sorted().toList());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8849")
    @Test
    @DisplayName("every integration test that cleans up, revokes or sets what all tests share of the stored sign-ins holds the rows "
            + "of the shared database alone")
    void aDatabaseWideCleanupHoldsTheStoredRows() throws IOException {
        Scan found = scan(BuildScriptRulesTest.repoRoot());

        assertThat(found.calls()).as("the calls of the integration tests were found").isPositive();
        assertThat(found.unguarded()).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-NEWE02")
    @Test
    @DisplayName("the lock of a method, also of a nested class, ends with that method, and only a lock of the reached rows that "
            + "holds them alone counts, for a revocation of everything and a change of a setting too")
    void aLockReachesItsOwnMemberAndRowsAlone(@TempDir Path root) throws IOException {
        Path folder = Files.createDirectories(root.resolve("module/src/integrationTest/java"));
        Files.writeString(folder.resolve("SampleTest.java"), """
                @ResourceLock(value = StoredRows.OAUTH, mode = ResourceAccessMode.READ)
                class SampleTest {

                    @Nested
                    class Inner {

                        @ResourceLock(value = StoredRows.OAUTH, mode = ResourceAccessMode.READ_WRITE)
                        void alone() {
                            admin.revokeAllFamilies(reason, OWNER);
                        }

                        void after() {
                            post("/api/oauth-grants/revoke-all");
                        }
                    }

                    @ResourceLock(value = StoredRows.ADMIN_SESSIONS,
                            mode = ResourceAccessMode.READ_WRITE)
                    void otherRows() {
                        jdbc.sql("DELETE FROM oauth_key_request").update();
                        sessions.revokeAll(OWNER);
                    }

                    void set() {
                        settings.update(new UpdateSettingCommand(state), OWNER);
                        read("/api/oauth-settings");
                    }
                }
                """);

        Scan found = scan(root);

        String path = "module/src/integrationTest/java/SampleTest.java:";
        assertThat(found.calls()).isEqualTo(5);
        assertThat(found.unguarded()).containsExactly(path + 13, path + 20, path + 25);
    }
}
