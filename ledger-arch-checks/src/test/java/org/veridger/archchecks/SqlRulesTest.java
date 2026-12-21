// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.archchecks;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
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
 * Cross-module SQL and transaction rules (ARC-SQL): append-only tables derived from {@code dml-grants.sql} are never
 * mutated with UPDATE or DELETE in repository SQL, schemas contain no multi-tenant/multi-user columns, and every
 * production module declared in {@code settings.gradle.kts} passes shared {@link CodingScan} checks.
 */
class SqlRulesTest {

    private static final String DML_GRANTS_PATH = "ledger-database/src/main/resources/db-templates/dml-grants.sql";
    private static final String SCHEMA_HISTORY_REPO =
            "ledger-database/src/main/java/org/veridger/database/repository/SchemaHistoryRepository.java";
    private static final String TEST_CASE_BACKFILL_REPO =
            "ledger-database/src/main/java/org/veridger/database/repository/TestCaseV17BackfillRepository.java";
    private static final Pattern MUTATING_VERB = Pattern.compile(
            "(?is)\\b(update\\s+(?:only\\s+)?|delete\\s+from\\s+|merge\\s+into\\s+|truncate\\s+(?:table\\s+)?(?:only\\s+)?)"
                    + "(?:[a-z_][a-z0-9_]*\\s*\\.\\s*)?([a-z_][a-z0-9_]*)\\b");
    private static final Pattern INSERT_ON_CONFLICT_UPDATE = Pattern.compile(
            "(?is)\\binsert\\s+into\\s+(?:[a-z_][a-z0-9_]*\\s*\\.\\s*)?([a-z_][a-z0-9_]*)\\b[^;]{0,600}?\\bon\\s+conflict\\b[^;]{0,200}?\\bdo\\s+update\\b");
    private static final Pattern GENERATE_UPSERT_CALL = Pattern.compile(
            "(?s)\\bgenerateUpsert\\s*\\(\\s*\"(?:[a-z_][a-z0-9_]*\\.)?([a-z_][a-z0-9_]*)\"");
    private static final Pattern COMMENTS = Pattern.compile("/\\*[\\s\\S]*?\\*/|//[^\\n]*");
    private static final Pattern INCLUDE_CALL = Pattern.compile("\\binclude\\s*\\(([^)]*)\\)");
    private static final Pattern QUOTED_MODULE = Pattern.compile("\"([^\"]+)\"");
    private static final List<String> MULTI_TENANT_TOKENS = List.of(
            "tenant_id", "organization_id", "org_id", "workspace_id", "multi_user");

    record Mutation(String verb, String table) {
    }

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

    static Set<String> parseAppendOnlyTables(String dmlGrantsSql) {
        Set<String> tables = new LinkedHashSet<>();
        for (String rawLine : dmlGrantsSql.lines().toList()) {
            String line = rawLine.strip();
            if (line.isEmpty() || line.startsWith("--")) {
                continue;
            }
            String upper = line.toUpperCase(Locale.ROOT);
            if (!upper.startsWith("GRANT ")) {
                continue;
            }
            int onIndex = upper.indexOf(" ON ");
            int toIndex = onIndex < 0 ? -1 : upper.indexOf(" TO ", onIndex + 4);
            if (onIndex < 0 || toIndex < 0) {
                continue;
            }
            String privileges = upper.substring("GRANT ".length(), onIndex);
            if (privileges.contains("UPDATE") || privileges.contains("DELETE")) {
                continue;
            }
            String table = line.substring(onIndex + 4, toIndex).strip().toLowerCase(Locale.ROOT);
            if (!table.isEmpty()) {
                tables.add(table);
            }
        }
        return Set.copyOf(tables);
    }

    static List<String> parseIncludedModules(String settingsGradleKts) {
        String uncommented = COMMENTS.matcher(settingsGradleKts).replaceAll(" ");
        Set<String> modules = new LinkedHashSet<>();
        Matcher include = INCLUDE_CALL.matcher(uncommented);
        while (include.find()) {
            Matcher quoted = QUOTED_MODULE.matcher(include.group(1));
            while (quoted.find()) {
                String raw = quoted.group(1).strip();
                if (raw.startsWith(":")) {
                    raw = raw.substring(1);
                }
                if (!raw.isEmpty()) {
                    modules.add(raw);
                }
            }
        }
        return List.copyOf(modules);
    }

    static List<Mutation> findAppendOnlyMutations(String source, Set<String> appendOnlyTables) {
        List<Mutation> mutated = new ArrayList<>();
        Matcher matcher = MUTATING_VERB.matcher(source);
        while (matcher.find()) {
            String leading = matcher.group(1).stripLeading().toUpperCase(Locale.ROOT);
            String verb;
            if (leading.startsWith("UPDATE")) {
                verb = "UPDATE";
            } else if (leading.startsWith("DELETE")) {
                verb = "DELETE";
            } else if (leading.startsWith("MERGE")) {
                verb = "MERGE";
            } else {
                verb = "TRUNCATE";
            }
            String table = matcher.group(2).toLowerCase(Locale.ROOT);
            if (appendOnlyTables.contains(table)) {
                mutated.add(new Mutation(verb, table));
            }
        }
        Matcher conflict = INSERT_ON_CONFLICT_UPDATE.matcher(source);
        while (conflict.find()) {
            String table = conflict.group(1).toLowerCase(Locale.ROOT);
            if (appendOnlyTables.contains(table)) {
                mutated.add(new Mutation("UPSERT", table));
            }
        }
        Matcher upsert = GENERATE_UPSERT_CALL.matcher(source);
        while (upsert.find()) {
            String table = upsert.group(1).toLowerCase(Locale.ROOT);
            if (appendOnlyTables.contains(table)) {
                mutated.add(new Mutation("UPSERT", table));
            }
        }
        return mutated;
    }

    /**
     * Only two owner-DDL bookkeeping paths are allowed to {@code UPDATE} append-only tables:
     * {@code SchemaHistoryRepository.succeed} ({@code UPDATE schema_history} from {@code FAILED} to {@code SUCCEEDED})
     * and {@code TestCaseV17BackfillRepository} ({@code UPDATE test_result} and {@code UPDATE test_case_alias} during
     * one-time v17 primary-key renumbering under the DDL owner account). Every other mutation, including any
     * {@code DELETE} or mutation of other append-only tables or from any other file, is forbidden.
     */
    static boolean isAllowedOwnerDdlBookkeeping(String relativePath, Mutation mutation) {
        if (SCHEMA_HISTORY_REPO.equals(relativePath)
                && "UPDATE".equals(mutation.verb())
                && "schema_history".equals(mutation.table())) {
            return true;
        }
        return TEST_CASE_BACKFILL_REPO.equals(relativePath)
                && "UPDATE".equals(mutation.verb())
                && ("test_result".equals(mutation.table()) || "test_case_alias".equals(mutation.table()));
    }

    @Test
    @DisplayName("Repository and migration code never issues UPDATE or DELETE on append-only tables derived from dml-grants.sql")
    void appendOnlyTablesHaveNoUpdateOrDeleteInMainJava() throws IOException {
        Path root = BuildScriptRulesTest.repoRoot();
        Set<String> appendOnlyTables = parseAppendOnlyTables(Files.readString(root.resolve(DML_GRANTS_PATH)));
        assertThat(appendOnlyTables)
                .as("append-only tables derived from dml-grants.sql")
                .contains("test_completion_waiver", "history", "owner_audit", "schema_history")
                .hasSizeGreaterThanOrEqualTo(32);

        List<String> included = parseIncludedModules(Files.readString(root.resolve("settings.gradle.kts")));
        List<Path> mainJava = new ArrayList<>();
        for (String module : included) {
            mainJava.addAll(filesUnder(root.resolve(module).resolve("src/main/java"), ".java"));
        }
        assertThat(mainJava).isNotEmpty();
        List<String> problems = new ArrayList<>();
        for (Path file : mainJava) {
            String relative = root.relativize(file).toString().replace('\\', '/');
            for (Mutation mutation : findAppendOnlyMutations(Files.readString(file), appendOnlyTables)) {
                if (!isAllowedOwnerDdlBookkeeping(relative, mutation)) {
                    problems.add(relative + ": " + mutation.verb() + " on append-only table '" + mutation.table() + "'");
                }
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
    @DisplayName("Production source across all included modules in settings.gradle.kts passes shared CodingScan string and catch rules")
    void productionSourcesPassCodingScan() throws IOException {
        Path root = BuildScriptRulesTest.repoRoot();
        List<String> included = parseIncludedModules(Files.readString(root.resolve("settings.gradle.kts")));
        List<Path> mainDirs = included.stream()
                .map(name -> root.resolve(name).resolve("src/main/java"))
                .filter(Files::isDirectory)
                .toList();
        assertThat(mainDirs)
                .contains(root.resolve("ledger-test-adapter/src/main/java"))
                .hasSizeGreaterThanOrEqualTo(13);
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
    @DisplayName("Negative control: append-only SQL scan catches test_completion_waiver and owner_audit mutations and CodingScan flags variable.equals without false-positiving on Objects.equals")
    void negativeControlsCatchAppendOnlyMutationsAndStringIssues(@TempDir Path dir) throws IOException {
        Path root = BuildScriptRulesTest.repoRoot();
        Set<String> appendOnly = parseAppendOnlyTables(Files.readString(root.resolve(DML_GRANTS_PATH)));
        assertThat(appendOnly).contains("test_completion_waiver", "owner_audit", "history", "schema_history")
                .doesNotContain("common_code", "task", "issue");

        assertThat(findAppendOnlyMutations("UPDATE test_completion_waiver SET reason = 'x' WHERE history_id = 1", appendOnly))
                .containsExactly(new Mutation("UPDATE", "test_completion_waiver"));
        assertThat(findAppendOnlyMutations("DELETE FROM test_completion_waiver WHERE history_id = 1", appendOnly))
                .containsExactly(new Mutation("DELETE", "test_completion_waiver"));
        assertThat(findAppendOnlyMutations("UPDATE owner_audit SET actor = 'x'", appendOnly))
                .containsExactly(new Mutation("UPDATE", "owner_audit"));
        assertThat(findAppendOnlyMutations("DELETE FROM owner_audit WHERE id = 1", appendOnly))
                .containsExactly(new Mutation("DELETE", "owner_audit"));
        assertThat(findAppendOnlyMutations("UPDATE ONLY history SET note = 'x'", appendOnly))
                .containsExactly(new Mutation("UPDATE", "history"));
        assertThat(findAppendOnlyMutations("DELETE FROM schema_history WHERE version = 1", appendOnly))
                .containsExactly(new Mutation("DELETE", "schema_history"));
        assertThat(findAppendOnlyMutations("UPDATE ledger.test_result SET outcome = 'PASS'", appendOnly))
                .containsExactly(new Mutation("UPDATE", "test_result"));
        assertThat(findAppendOnlyMutations("MERGE INTO ledger.owner_audit t USING s ON t.id = s.id WHEN MATCHED THEN UPDATE SET a = 1", appendOnly))
                .containsExactly(new Mutation("MERGE", "owner_audit"));
        assertThat(findAppendOnlyMutations("TRUNCATE TABLE ledger.history", appendOnly))
                .containsExactly(new Mutation("TRUNCATE", "history"));
        assertThat(findAppendOnlyMutations("INSERT INTO ledger.test_result (id) VALUES (1) ON CONFLICT (id) DO UPDATE SET outcome = 'PASS'", appendOnly))
                .containsExactly(new Mutation("UPSERT", "test_result"));
        assertThat(findAppendOnlyMutations("sqlBuilder.generateUpsert(\"test_result\", List.of(\"id\"), List.of(\"outcome\"))", appendOnly))
                .containsExactly(new Mutation("UPSERT", "test_result"));
        assertThat(findAppendOnlyMutations("UPDATE common_code SET state = 'ACTIVE'", appendOnly)).isEmpty();

        assertThat(isAllowedOwnerDdlBookkeeping(SCHEMA_HISTORY_REPO, new Mutation("UPDATE", "schema_history"))).isTrue();
        assertThat(isAllowedOwnerDdlBookkeeping(SCHEMA_HISTORY_REPO, new Mutation("DELETE", "schema_history"))).isFalse();
        assertThat(isAllowedOwnerDdlBookkeeping(SCHEMA_HISTORY_REPO, new Mutation("UPDATE", "test_completion_waiver")))
                .isFalse();
        assertThat(isAllowedOwnerDdlBookkeeping(
                "ledger-database/src/main/java/org/veridger/database/LedgerDatabaseConfiguration.java",
                new Mutation("UPDATE", "schema_history"))).isFalse();

        assertThat(isAllowedOwnerDdlBookkeeping(TEST_CASE_BACKFILL_REPO, new Mutation("UPDATE", "test_result")))
                .isTrue();
        assertThat(isAllowedOwnerDdlBookkeeping(TEST_CASE_BACKFILL_REPO, new Mutation("UPDATE", "test_case_alias")))
                .isTrue();
        assertThat(isAllowedOwnerDdlBookkeeping(TEST_CASE_BACKFILL_REPO, new Mutation("DELETE", "test_result")))
                .isFalse();
        assertThat(isAllowedOwnerDdlBookkeeping(TEST_CASE_BACKFILL_REPO, new Mutation("DELETE", "test_case_alias")))
                .isFalse();
        assertThat(isAllowedOwnerDdlBookkeeping(TEST_CASE_BACKFILL_REPO, new Mutation("UPDATE", "test_completion_waiver")))
                .isFalse();
        assertThat(isAllowedOwnerDdlBookkeeping(
                "ledger-database/src/main/java/org/veridger/database/LedgerDatabaseConfiguration.java",
                new Mutation("UPDATE", "test_result"))).isFalse();
        assertThat(isAllowedOwnerDdlBookkeeping(
                "ledger-database/src/main/java/org/veridger/database/LedgerDatabaseConfiguration.java",
                new Mutation("UPDATE", "test_case_alias"))).isFalse();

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
