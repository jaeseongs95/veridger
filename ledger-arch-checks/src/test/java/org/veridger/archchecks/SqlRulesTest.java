// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.archchecks;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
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
    /** A table name with an optional schema; the group is the name without the schema. */
    private static final String TABLE = "(?:[a-z_]\\w*+ ?\\. ?)?([a-z_]\\w*+)";
    /** The end of a literal that goes on with an expression the scan cannot read; the group is the expression. */
    private static final String EXPRESSION = "\" ?\\+ ?([\\w.]+)";
    // The patterns below read the text that sqlText makes: one space for any white space, no comments.
    private static final Pattern MUTATING_VERB = Pattern.compile(
            "(?i)\\b((?<!\\bfor )(?<!\\bkey )update|delete from|merge into|truncate(?: table)?) (?:only )?(?:\\( ?)?"
                    + "(?:" + TABLE + "|" + EXPRESSION + ")");
    private static final Pattern INSERT = Pattern.compile("(?i)\\binsert into (?:" + TABLE + "|" + EXPRESSION + ")");
    private static final Pattern CONFLICT_UPDATE = Pattern.compile("(?i)\\bon conflict\\b.*?\\bdo update\\b");
    /** The first argument of a call; the declaration of the method, whose first word is a type, is no call. */
    private static final Pattern GENERATE_UPSERT_CALL = Pattern.compile(
            "(?i)\\bgenerateUpsert ?\\( ?(?:\"" + TABLE + "\" ?,|(?!String )([^,]+),)");
    private static final Pattern STRING_CONSTANT = Pattern.compile(
            "\\b(?:static\\s+final|final\\s+static)\\s+String\\s+(\\w+)\\s*=\\s*\"([^\"]*)\"\\s*;");
    private static final Pattern LITERAL = Pattern.compile("\"[^\"]*\"");
    /** A literal, or a name that is neither qualified, called nor assigned. */
    private static final Pattern LITERAL_OR_NAME = Pattern.compile(
            "\"[^\"]*\"|(?<![\\w.])[A-Za-z_]\\w*+(?!\\s*\\()(?!\\s*=[^=])");
    private static final Pattern CONCATENATION = Pattern.compile("\"\\s*\\+\\s*\"");
    private static final Pattern SQL_TEXT_OR_COMMENT = Pattern.compile("(?s)'[^']*'|/\\*.*?\\*/|--[^\\n]*");
    private static final Pattern GRANT_ON_TABLES = Pattern.compile(
            "(?is)^\\s*grant\\s+(.+?)\\s+on\\s+(?:table\\s+)?(?!(?:schema|sequence|database|function|all)\\s)(.+?)\\s+to\\s");
    private static final Pattern COMMENTS = Pattern.compile("/\\*[\\s\\S]*?\\*/|//[^\\n]*");
    private static final Pattern INCLUDE_CALL = Pattern.compile("\\binclude\\s*\\(([^)]*)\\)");
    private static final Pattern QUOTED_MODULE = Pattern.compile("\"([^\"]+)\"");
    private static final List<String> MULTI_TENANT_TOKENS = List.of(
            "tenant_id", "organization_id", "org_id", "workspace_id", "multi_user");

    /** @param table the append-only table, or the expression that names a table the scan cannot read */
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

    /**
     * The tables that the template grants the application account without UPDATE and DELETE, all grants of a table taken together.
     */
    static Set<String> parseAppendOnlyTables(String dmlGrantsSql) {
        Set<String> granted = new LinkedHashSet<>();
        Set<String> changeable = new LinkedHashSet<>();
        for (String statement : withoutSqlComments(dmlGrantsSql).split(";")) {
            Matcher grant = GRANT_ON_TABLES.matcher(statement);
            if (!grant.find()) {
                continue;
            }
            String privileges = grant.group(1).toUpperCase(Locale.ROOT);
            boolean changes = privileges.contains("UPDATE") || privileges.contains("DELETE") || privileges.startsWith("ALL");
            for (String name : grant.group(2).split(",")) {
                String table = name.substring(name.lastIndexOf('.') + 1).strip().toLowerCase(Locale.ROOT);
                granted.add(table);
                if (changes) {
                    changeable.add(table);
                }
            }
        }
        granted.removeAll(changeable);
        return Set.copyOf(granted);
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

    /**
     * The source as the patterns read it: without the comments of Java and of the SQL in its literals, with the literals of a
     * concatenation joined, the string constants of the source put in place of their names, and one space for any white space.
     */
    static String sqlText(String source) {
        String text = joinLiterals(CodingScan.LEXEME.matcher(source).replaceAll(
                lexeme -> Matcher.quoteReplacement(readableLexeme(lexeme.group()))));
        String before;
        do {
            before = text;
            Map<String, String> constants = new HashMap<>();
            Matcher constant = STRING_CONSTANT.matcher(before);
            while (constant.find()) {
                constants.put(constant.group(1), "\"" + constant.group(2) + "\"");
            }
            text = joinLiterals(LITERAL_OR_NAME.matcher(before).replaceAll(
                    part -> Matcher.quoteReplacement(constants.getOrDefault(part.group(), part.group()))));
        } while (!text.equals(before));
        return LITERAL.matcher(text)
                .replaceAll(literal -> Matcher.quoteReplacement(withoutSqlComments(literal.group())))
                .replaceAll("\\s+", " ");
    }

    /** A comment becomes a space; a literal keeps its text without the double quotes in it, so its end is the next double quote. */
    private static String readableLexeme(String lexeme) {
        if (lexeme.startsWith("/")) {
            return " ";
        }
        if (lexeme.startsWith("'")) {
            return lexeme.replace('"', ' ');
        }
        return "\"" + lexeme.replace("\\n", "\n").replace("\\\"", "").replace("\"", "") + "\"";
    }

    private static String joinLiterals(String text) {
        return CONCATENATION.matcher(text).replaceAll("");
    }

    /** The SQL without its comments; a semicolon inside a quoted value becomes a space, so each one left ends a statement. */
    private static String withoutSqlComments(String sql) {
        return SQL_TEXT_OR_COMMENT.matcher(sql).replaceAll(part -> part.group().startsWith("'")
                ? Matcher.quoteReplacement(part.group().replace(';', ' ')) : " ");
    }

    /**
     * The statements of a source that change a row of an append-only table. A statement whose table the scan cannot read (an
     * expression that is no constant of the same source) is one of them, because nothing shows that its table may change.
     */
    static List<Mutation> findAppendOnlyMutations(String source, Set<String> appendOnlyTables) {
        String text = sqlText(source);
        Set<Mutation> mutated = new LinkedHashSet<>();
        Matcher matcher = MUTATING_VERB.matcher(text);
        while (matcher.find()) {
            String verb = matcher.group(1).split(" ")[0].toUpperCase(Locale.ROOT);
            addForbidden(mutated, verb, matcher.group(2), matcher.group(3), appendOnlyTables);
        }
        for (String statement : text.split(";")) {
            // an INSERT reaches to the next one of the same statement
            for (String insert : statement.split("(?i)(?=\\binsert into )")) {
                Matcher into = INSERT.matcher(insert);
                if (into.find() && CONFLICT_UPDATE.matcher(insert).find()) {
                    addForbidden(mutated, "UPSERT", into.group(1), into.group(2), appendOnlyTables);
                }
            }
        }
        Matcher upsert = GENERATE_UPSERT_CALL.matcher(text);
        while (upsert.find()) {
            addForbidden(mutated, "UPSERT", upsert.group(1), upsert.group(2), appendOnlyTables);
        }
        return List.copyOf(mutated);
    }

    private static void addForbidden(Set<Mutation> mutated, String verb, @Nullable String table, @Nullable String expression,
            Set<String> appendOnlyTables) {
        if (table == null) {
            mutated.add(new Mutation(verb, String.valueOf(expression).strip()));
        } else {
            String name = table.toLowerCase(Locale.ROOT);
            if (appendOnlyTables.contains(name)) {
                mutated.add(new Mutation(verb, name));
            }
        }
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
    @DisplayName("Negative control: every written form of a mutation of an append-only table is found, whatever stands between its words")
    void everyFormOfAMutationIsFound() {
        Set<String> appendOnly = Set.of("history", "test_result");
        String longColumns = "a_long_column_name, ".repeat(200);
        Map<String, Mutation> forms = Map.ofEntries(
                Map.entry("DELETE FROM ONLY history WHERE id = 1", new Mutation("DELETE", "history")),
                Map.entry("DELETE FROM ONLY (ledger.history)", new Mutation("DELETE", "history")),
                Map.entry("MERGE INTO ONLY history t USING s ON t.id = s.id", new Mutation("MERGE", "history")),
                Map.entry("TRUNCATE TABLE ONLY history", new Mutation("TRUNCATE", "history")),
                Map.entry("sql(\"DELETE FROM /*c*/ history\")", new Mutation("DELETE", "history")),
                Map.entry("sql(\"DELETE /* a ; b */ FROM ONLY /**/ ledger . history\")", new Mutation("DELETE", "history")),
                Map.entry("sql(\"UPDATE -- why\\n history SET note = 'x'\")", new Mutation("UPDATE", "history")),
                Map.entry("sql(\"\"\"\n    UPDATE -- why\n    \"history\" SET note = 'x'\n    \"\"\")", new Mutation("UPDATE", "history")),
                Map.entry("sql(\"DELETE FROM \"\n + \"history\")", new Mutation("DELETE", "history")),
                Map.entry("static final String T = \"history\"; void f() { sql(\"DELETE FROM \" + T + \" WHERE id = 1\"); }",
                        new Mutation("DELETE", "history")),
                Map.entry("sql(\"DELETE FROM \" + Tables.HISTORY)", new Mutation("DELETE", "Tables.HISTORY")),
                Map.entry("sql(\"INSERT INTO test_result (" + longColumns + "id) VALUES (';') ON CONFLICT (" + longColumns
                        + "id) DO UPDATE SET note = 'x'\")", new Mutation("UPSERT", "test_result")),
                Map.entry("static final String T = \"test_result\"; void f() { b.generateUpsert(T, COLUMNS, KEY, UPDATED); }",
                        new Mutation("UPSERT", "test_result")),
                Map.entry("b.generateUpsert(Tables.RESULT, COLUMNS, KEY, UPDATED)", new Mutation("UPSERT", "Tables.RESULT")),
                Map.entry("b.generateUpsert(\"ledger.test_result\", COLUMNS, KEY, UPDATED)", new Mutation("UPSERT", "test_result")));

        assertThat(forms).allSatisfy((source, mutation) ->
                assertThat(findAppendOnlyMutations(source, appendOnly)).containsExactly(mutation));
    }

    @Test
    @DisplayName("Text that changes no append-only table is not taken for a mutation: a comment, a row lock, an insert alone, another table and the declaration of the upsert")
    void otherTextIsNoMutation() {
        Set<String> appendOnly = Set.of("history", "test_result");

        assertThat(List.of("// DELETE FROM history\n/* UPDATE history */ sql(\"SELECT 1 /* UPDATE history */\")",
                "sql(\"SELECT id FROM task FOR UPDATE \" + suffix)",
                "sql(\"INSERT INTO history (id) VALUES (1)\"); sql(\"INSERT INTO task (id) VALUES (1) ON CONFLICT (id) DO UPDATE SET n = 1\")",
                "sql(\"INSERT INTO history (id) VALUES (1) ON CONFLICT (id) DO NOTHING\")",
                "static final String T = \"task\"; void f() { sql(\"DELETE FROM ONLY \" + T); b.generateUpsert(T, C, K, U); }",
                "public String generateUpsert(String table, List<String> columns) { return null; }"))
                .allSatisfy(source -> assertThat(findAppendOnlyMutations(source, appendOnly)).isEmpty());
    }

    @Test
    @DisplayName("A grant is read in every written form: ON TABLE, several tables, several lines, comments, a schema, and several grants of one table")
    void everyFormOfAGrantIsRead() {
        assertThat(parseAppendOnlyTables("""
                -- GRANT SELECT ON commented TO app;
                GRANT USAGE ON SCHEMA ledger TO app;
                GRANT SELECT, INSERT ON TABLE history TO app;
                grant select, insert
                    on table /* two */ ledger.owner_audit, test_result
                    to app;
                GRANT SELECT, INSERT, UPDATE ON TABLE task TO app;
                GRANT MAINTAIN ON TABLE task TO app;
                GRANT UPDATE (state) ON issue TO app;
                GRANT ALL PRIVILEGES ON TABLE spec TO app;
                """)).containsExactlyInAnyOrder("history", "owner_audit", "test_result");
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
