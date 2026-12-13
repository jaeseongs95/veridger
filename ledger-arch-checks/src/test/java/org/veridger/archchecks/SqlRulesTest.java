// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.archchecks;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.testing.CodingScan;

/**
 * Cross-module SQL and transaction rules (ARC-SQL): append-only tables are never mutated with UPDATE or DELETE in
 * repository SQL, schemas contain no multi-tenant/multi-user columns, and history writes remain guarded.
 */
class SqlRulesTest {

    private static final List<String> APPEND_ONLY_TABLES = List.of(
            "history", "owner_audit", "attachment", "attachment_file", "attachment_storage",
            "test_plan_rev", "test_plan_decision", "test_plan_member", "test_plan_diff", "test_case_alias",
            "test_run_shard", "test_result",
            "work_rule_ver", "work_rule_ver_phase", "work_rule_rev", "work_rule_rev_item",
            "project_rules_rev", "project_rules_rev_set", "work_rule_ack", "work_rule_waiver");
    private static final Pattern MUTATING_VERB = Pattern.compile(
            "(?is)\\b(?:update\\s+(?:only\\s+)?|delete\\s+from\\s+)([a-z_][a-z0-9_]*)\\b");
    private static final List<String> MULTI_TENANT_TOKENS = List.of(
            "tenant_id", "organization_id", "org_id", "workspace_id", "multi_user");

    private static List<Path> filesUnder(Path dir, String extension) {
        if (!Files.isDirectory(dir)) {
            return List.of();
        }
        try (Stream<Path> walk = Files.walk(dir)) {
            return walk.filter(p -> p.toString().endsWith(extension)).sorted().toList();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static List<String> findAppendOnlyMutations(String source) {
        List<String> mutated = new ArrayList<>();
        Matcher matcher = MUTATING_VERB.matcher(source);
        while (matcher.find()) {
            String table = matcher.group(1).toLowerCase(Locale.ROOT);
            if (APPEND_ONLY_TABLES.contains(table)) {
                mutated.add(table);
            }
        }
        return mutated;
    }

    @Test
    @DisplayName("Repository and migration code never issues UPDATE or DELETE on append-only tables")
    void appendOnlyTablesHaveNoUpdateOrDeleteInMainJava() throws IOException {
        Path root = BuildScriptRulesTest.repoRoot();
        List<Path> databaseJava = filesUnder(root.resolve("ledger-database/src/main/java"), ".java");
        List<Path> migrateJava = filesUnder(root.resolve("ledger-migrate-1x/src/main/java"), ".java");
        assertThat(databaseJava).isNotEmpty();
        assertThat(migrateJava).isNotEmpty();
        List<Path> repoJava = new ArrayList<>(databaseJava.size() + migrateJava.size());
        repoJava.addAll(databaseJava);
        repoJava.addAll(migrateJava);
        List<String> problems = new ArrayList<>();
        for (Path file : repoJava) {
            for (String table : findAppendOnlyMutations(Files.readString(file))) {
                problems.add(root.relativize(file) + ": mutates append-only table '" + table + "'");
            }
        }
        assertThat(problems).isEmpty();
    }

    @Test
    @DisplayName("Schema migrations contain no multi-tenant or multi-user scoping columns")
    void schemasStaySingleOwnerWithoutMultiTenantColumns() throws IOException {
        Path root = BuildScriptRulesTest.repoRoot();
        List<Path> sqlFiles = filesUnder(root.resolve("ledger-database/src/main/resources/db"), ".sql");
        assertThat(sqlFiles).isNotEmpty();
        List<String> problems = new ArrayList<>();
        for (Path sql : sqlFiles) {
            String lowered = Files.readString(sql).toLowerCase(Locale.ROOT);
            for (String token : MULTI_TENANT_TOKENS) {
                if (lowered.contains(token)) {
                    problems.add(root.relativize(sql) + ": contains multi-tenant column/token '" + token + "'");
                }
            }
        }
        assertThat(problems).isEmpty();
    }

    @Test
    @DisplayName("Production source across all modules passes shared CodingScan string and catch rules")
    void productionSourcesPassCodingScan() {
        Path root = BuildScriptRulesTest.repoRoot();
        List<Path> mainDirs = List.of(
                "ledger-domain", "ledger-attestation", "ledger-files", "ledger-database",
                "ledger-application", "ledger-mcp-server", "ledger-admin-web", "ledger-cli",
                "ledger-seed", "ledger-hook-client", "ledger-client-hook", "ledger-migrate-1x")
                .stream()
                .map(name -> root.resolve(name).resolve("src/main/java"))
                .filter(Files::isDirectory)
                .toList();
        assertThat(mainDirs).hasSize(12);
        List<String> catchProblems = CodingScan.catchProblems(
                Set.of("McpCheckCommand.java", "ToolResults.java"),
                "driver",
                mainDirs.toArray(Path[]::new));
        assertThat(catchProblems).isEmpty();
        List<String> stringProblems = CodingScan.stringProblems(
                Set.of("PageCursor.java", "SystemServiceControl.java"),
                mainDirs.toArray(Path[]::new));
        assertThat(stringProblems).isEmpty();
    }

    @Test
    @DisplayName("Negative control: append-only SQL scan catches owner_audit mutations and CodingScan flags variable.equals without false-positiving on Objects.equals")
    void negativeControlsCatchAppendOnlyMutationsAndStringIssues(@TempDir Path dir) throws IOException {
        assertThat(findAppendOnlyMutations("UPDATE owner_audit SET actor = 'x'")).containsExactly("owner_audit");
        assertThat(findAppendOnlyMutations("DELETE FROM owner_audit WHERE id = 1")).containsExactly("owner_audit");
        assertThat(findAppendOnlyMutations("UPDATE ONLY history SET note = 'x'")).containsExactly("history");
        assertThat(findAppendOnlyMutations("UPDATE common_code SET state = 'ACTIVE'")).isEmpty();

        Files.writeString(dir.resolve("Good.java"), """
                import java.util.Objects;
                class Good {
                    boolean ok(String x) {
                        return Objects.equals("literal", x) && java.util.Objects.equals("a" + x, x);
                    }
                }
                """);
        assertThat(CodingScan.stringProblems(Set.of(), dir)).isEmpty();

        Path badDir = Files.createDirectories(dir.resolve("bad"));
        Files.writeString(badDir.resolve("BadEquals.java"), """
                class BadEquals {
                    boolean bad(String value) {
                        return value.equals("literal");
                    }
                }
                """);
        Files.writeString(badDir.resolve("BadObjectsVar.java"), """
                class BadObjectsVar {
                    boolean bad(String myObjects) {
                        return myObjects.equals("literal");
                    }
                }
                """);
        assertThat(CodingScan.stringProblems(Set.of(), badDir)).hasSize(2);
    }
}
