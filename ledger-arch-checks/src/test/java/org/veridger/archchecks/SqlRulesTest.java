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
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.testing.CodingScan;

/**
 * Cross-module SQL and transaction rules (ARC-SQL): append-only tables derived from {@code dml-grants.sql} are never
 * mutated with UPDATE or DELETE in repository SQL, schemas contain no multi-tenant/multi-user columns, and every
 * production module declared in {@code settings.gradle.kts} passes shared {@link CodingScan} checks.
 */
@VeridgerKind("UNIT")
class SqlRulesTest {

    private static final String DML_GRANTS_PATH = "ledger-database/src/main/resources/db-templates/dml-grants.sql";
    private static final String SCHEMA_HISTORY_REPO =
            "ledger-database/src/main/java/org/veridger/database/repository/SchemaHistoryRepository.java";
    /**
     * A table name with an optional schema; the group is the name without the schema. It is no whole name when the text goes on
     * with a format mark, or when its literal is joined to an expression.
     */
    private static final String TABLE = "(?:[a-z_]\\w*+ ?\\. ?)?([a-z_]\\w*+)(?![%{$]| ?\\.|\" ?\\+)";
    /** What stands where a table is expected and is no name that the scan can read; the group is the expression. */
    private static final String UNREADABLE = "(?:\\w*+\" ?\\+ ?)?([\\w.]+(?![\\w.%{$])|\\S+)";
    // The patterns below read the text that sqlText makes: one space for any white space, no comments.
    /** In lower case, "update" is also a word of messages and a name in Java: there a table name or a SET must follow it. */
    private static final Pattern MUTATING_VERB = Pattern.compile(
            "(?i)\\b((?<!\\bfor )(?<!\\bkey )(?:(?-i:UPDATE)|update(?= [a-z_]|[^;]*\\bset ))|delete from|merge into"
                    + "|truncate(?: table)?)(?= )");
    private static final Pattern TARGET = Pattern.compile(
            "(?i)\\G ?(?:only\\b ?)?(?:\\( ?)?(?:" + TABLE + "|" + UNREADABLE + ")");
    private static final Pattern NEXT_TARGET = Pattern.compile("\\G ?\\*? ?\\)? ?,");
    private static final Pattern INSERT = Pattern.compile("(?i)\\binsert into (?:" + TABLE + "|" + UNREADABLE + ")");
    private static final Pattern CONFLICT_UPDATE = Pattern.compile("(?i)\\bon conflict\\b.*?\\bdo update\\b");
    /** The first argument of a call; the declaration of the method, whose first word is a type, is no call. */
    private static final Pattern GENERATE_UPSERT_CALL = Pattern.compile(
            "(?i)\\bgenerateUpsert ?\\( ?(?:\"" + TABLE + "\" ?,|(?!String )([^,]+),)");
    private static final Pattern STRING_CONSTANT = Pattern.compile(
            "\\b(?:static\\s+final|final\\s+static)\\s+String\\s+(\\w+)\\s*=\\s*\"([^\"]*)\"\\s*;");
    private static final Pattern JAVA_ESCAPE = Pattern.compile("(?s)\\\\(?:u+([0-9a-fA-F]{4})|[0-7]{1,3}|.)");
    private static final Pattern LITERAL = Pattern.compile("\"[^\"]*\"");
    /** A literal, or a name that is neither qualified, called nor assigned. */
    private static final Pattern LITERAL_OR_NAME = Pattern.compile(
            "\"[^\"]*\"|(?<![\\w.])[A-Za-z_]\\w*+(?!\\s*\\()(?!\\s*=[^=])");
    private static final Pattern CONCATENATION = Pattern.compile("\"\\s*\\+\\s*\"");
    private static final Pattern SQL_TEXT_OR_COMMENT = Pattern.compile("(?s)'[^']*'|/\\*.*?\\*/|--[^\\n\\r]*");
    private static final Pattern NOT_ON_TABLES = Pattern.compile("^(?:schema|sequence|database|function|all) ");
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
            String grant = String.join(" ", statement.strip().split("\\s+")).toLowerCase(Locale.ROOT);
            int on = grant.indexOf(" on ");
            int to = grant.indexOf(" to ", Math.max(on, 0));
            if (!grant.startsWith("grant ") || on < 0 || to < 0) {
                continue;
            }
            String tables = grant.substring(on + " on ".length(), to).replaceFirst("^table ", "");
            if (NOT_ON_TABLES.matcher(tables).find()) {
                continue;
            }
            String privileges = grant.substring("grant ".length(), on).toUpperCase(Locale.ROOT);
            boolean changes = privileges.contains("UPDATE") || privileges.contains("DELETE") || privileges.startsWith("ALL");
            for (String name : tables.split(",")) {
                String table = name.substring(name.lastIndexOf('.') + 1).strip();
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
        String text = JAVA_ESCAPE.matcher(lexeme).replaceAll(escape -> Matcher.quoteReplacement(escape.group(1) == null
                ? escape.group().translateEscapes() : Character.toString(Integer.parseInt(escape.group(1), 16))));
        return "\"" + text.replace("\"", "") + "\"";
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
            Matcher target = TARGET.matcher(text);
            Matcher next = NEXT_TARGET.matcher(text);
            int at = matcher.end();
            while (target.find(at)) {
                addForbidden(mutated, verb, target.group(1), target.group(2), appendOnlyTables);
                // only TRUNCATE takes a list of tables
                if (!"TRUNCATE".equals(verb) || !next.find(target.end())) {
                    break;
                }
                at = next.end();
            }
        }
        // an INSERT reaches to the next one: its conflict clause may be appended by a later statement of the code
        for (String insert : text.split("(?i)(?=\\binsert into )")) {
            Matcher into = INSERT.matcher(insert);
            if (into.find() && CONFLICT_UPDATE.matcher(insert).find()) {
                addForbidden(mutated, "UPSERT", into.group(1), into.group(2), appendOnlyTables);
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
     * Only one owner-DDL bookkeeping path is allowed to {@code UPDATE} an append-only table:
     * {@code SchemaHistoryRepository.succeed} ({@code UPDATE schema_history} from {@code FAILED} to {@code SUCCEEDED}).
     * Every other mutation, including any {@code DELETE} or mutation of other append-only tables or from any other file, is
     * forbidden.
     */
    static boolean isAllowedOwnerDdlBookkeeping(String relativePath, Mutation mutation) {
        return SCHEMA_HISTORY_REPO.equals(relativePath)
                && "UPDATE".equals(mutation.verb())
                && "schema_history".equals(mutation.table());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1706")
    @Test
    @DisplayName("Repository and migration code never issues UPDATE or DELETE on append-only tables derived from dml-grants.sql")
    void appendOnlyTablesHaveNoUpdateOrDeleteInMainJava() throws IOException {
        Path root = BuildScriptRulesTest.repoRoot();
        Set<String> appendOnlyTables = parseAppendOnlyTables(Files.readString(root.resolve(DML_GRANTS_PATH)));
        assertThat(appendOnlyTables)
                .as("append-only tables derived from dml-grants.sql")
                .contains("test_completion_waiver", "history", "owner_audit", "schema_history")
                .hasSizeGreaterThanOrEqualTo(31);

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

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1705")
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

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1704")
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
                Set.of("PageCursor.java"),
                mainDirs.toArray(Path[]::new));
        assertThat(stringProblems).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7023")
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

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7024")
    @Test
    @DisplayName("Negative control: a table of a list, behind any white space of Java, or in a clause appended later is found")
    void aTableIsFoundWhereverTheStatementHidesIt() {
        Set<String> appendOnly = Set.of("history");

        assertThat(List.of("TRUNCATE task, history", "TRUNCATE TABLE task, history", "TRUNCATE ONLY task, ledger.history",
                "TRUNCATE task *, ONLY (issue), history CASCADE"))
                .allSatisfy(source -> assertThat(findAppendOnlyMutations(source, appendOnly))
                        .containsExactly(new Mutation("TRUNCATE", "history")));
        assertThat(List.of("sql(\"DELETE\\tFROM\\thistory\")", "sql(\"DELETE\\r\\nFROM\\r\\nhistory\")",
                "sql(\"DELETE\\fFROM\\fhistory\")", "sql(\"DELETE\\40FROM\\shistory\")", "sql(\"DELETE\\u0020FROM history\")",
                "sql(\"DELETE -- why\\r FROM history\")"))
                .allSatisfy(source -> assertThat(findAppendOnlyMutations(source, appendOnly))
                        .containsExactly(new Mutation("DELETE", "history")));
        assertThat(findAppendOnlyMutations("sql(\"UPDATE\\thistory SET x=1\")", appendOnly))
                .containsExactly(new Mutation("UPDATE", "history"));
        assertThat(findAppendOnlyMutations("StringBuilder sb = new StringBuilder(\"INSERT INTO history (id) VALUES (1)\"); "
                + "sb.append(\" ON CONFLICT (id) DO UPDATE SET x = 1\");", appendOnly))
                .containsExactly(new Mutation("UPSERT", "history"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7025")
    @Test
    @DisplayName("Negative control: a table that arrives through formatting, concatenation or an append is a violation, because the scan cannot read it")
    void aTableThatCannotBeReadIsAViolation() {
        assertThat(List.of("sql(\"DELETE FROM %s WHERE id = 1\".formatted(\"history\"))",
                "sql(String.format(\"DELETE FROM %s\", \"history\"))",
                "sql(\"DELETE FROM ledger.%s\".formatted(table))",
                "sql(\"DELETE FROM his%s\".formatted(\"tory\"))",
                "sql(\"DELETE FROM \" + (flag ? \"task\" : \"history\"))",
                "sql(\"DELETE FROM \" + (\"history\"))",
                "String q = \"DELETE FROM ONLY \" + (\"history\");",
                "sql(\"DELETE FROM his\" + end)",
                "sql(\"DELETE FROM ledger.\" + table)",
                "sb.append(\"DELETE FROM \").append(table);"))
                .allSatisfy(source -> assertThat(findAppendOnlyMutations(source, Set.of("history")))
                        .singleElement().extracting(Mutation::verb).isEqualTo("DELETE"));
        assertThat(List.of("sql(\"UPDATE \").append(table)", "sql(\"update %s set x = 1\".formatted(table))"))
                .allSatisfy(source -> assertThat(findAppendOnlyMutations(source, Set.of("history")))
                        .singleElement().extracting(Mutation::verb).isEqualTo("UPDATE"));
        assertThat(findAppendOnlyMutations("sql(\"TRUNCATE task, \" + table)", Set.of("history")))
                .containsExactly(new Mutation("TRUNCATE", "table"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7026")
    @Test
    @DisplayName("Text that changes no append-only table is not taken for a mutation: a comment, a row lock, an insert alone, another table and the declaration of the upsert")
    void otherTextIsNoMutation() {
        Set<String> appendOnly = Set.of("history", "test_result");

        assertThat(List.of("// DELETE FROM history\n/* UPDATE history */ sql(\"SELECT 1 /* UPDATE history */\")",
                "sql(\"SELECT id FROM task FOR UPDATE \" + suffix)",
                "sql(\"INSERT INTO history (id) VALUES (1)\"); sql(\"INSERT INTO task (id) VALUES (1) ON CONFLICT (id) DO UPDATE SET n = 1\")",
                "sql(\"INSERT INTO history (id) VALUES (1) ON CONFLICT (id) DO NOTHING\")",
                "static final String T = \"task\"; void f() { sql(\"DELETE FROM ONLY \" + T); b.generateUpsert(T, C, K, U); }",
                "LOG.info(\"staged the update {} of {}\", update + 1, name);",
                "public String generateUpsert(String table, List<String> columns) { return null; }"))
                .allSatisfy(source -> assertThat(findAppendOnlyMutations(source, appendOnly)).isEmpty());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7027")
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

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1707")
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
        assertThat(findAppendOnlyMutations("UPDATE ledger.test_run_shard SET shard_no = 1", appendOnly))
                .containsExactly(new Mutation("UPDATE", "test_run_shard"));
        assertThat(findAppendOnlyMutations("MERGE INTO ledger.owner_audit t USING s ON t.id = s.id WHEN MATCHED THEN UPDATE SET a = 1", appendOnly))
                .containsExactly(new Mutation("MERGE", "owner_audit"));
        assertThat(findAppendOnlyMutations("TRUNCATE TABLE ledger.history", appendOnly))
                .containsExactly(new Mutation("TRUNCATE", "history"));
        assertThat(findAppendOnlyMutations("INSERT INTO ledger.test_run_shard (id) VALUES (1) ON CONFLICT (id) DO UPDATE SET shard_no = 1", appendOnly))
                .containsExactly(new Mutation("UPSERT", "test_run_shard"));
        assertThat(findAppendOnlyMutations("sqlBuilder.generateUpsert(\"test_run_shard\", List.of(\"id\"), List.of(\"shard_no\"))", appendOnly))
                .containsExactly(new Mutation("UPSERT", "test_run_shard"));
        assertThat(findAppendOnlyMutations("UPDATE common_code SET state = 'ACTIVE'", appendOnly)).isEmpty();

        assertThat(isAllowedOwnerDdlBookkeeping(SCHEMA_HISTORY_REPO, new Mutation("UPDATE", "schema_history"))).isTrue();
        assertThat(isAllowedOwnerDdlBookkeeping(SCHEMA_HISTORY_REPO, new Mutation("DELETE", "schema_history"))).isFalse();
        assertThat(isAllowedOwnerDdlBookkeeping(SCHEMA_HISTORY_REPO, new Mutation("UPDATE", "test_completion_waiver")))
                .isFalse();
        assertThat(isAllowedOwnerDdlBookkeeping(
                "ledger-database/src/main/java/org/veridger/database/LedgerDatabaseConfiguration.java",
                new Mutation("UPDATE", "schema_history"))).isFalse();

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
