// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.archchecks;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.MatchResult;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.testing.CodingScan;
import org.veridger.testing.SourceRules;

/**
 * Cross-module SQL and transaction rules (ARC-SQL): append-only tables derived from {@code dml-grants.sql} are never
 * mutated with UPDATE or DELETE by the main code, and every source set of every module declared in
 * {@code settings.gradle.kts} passes the shared {@link CodingScan} checks. The migrations are not held to the first rule: they run
 * as the owner of the schema and fill the columns that they add, also those of an append-only table.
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
    /**
     * In lower case, "update" is also a word of messages and a name in Java: there a SET must follow it, or it starts a literal
     * that ends with the verb or its table, so the statement goes on elsewhere. A parenthesis may follow a verb without a space; after a
     * single lower-case word that is read as SQL only at the start of a literal, because it is a call in Java.
     */
    private static final Pattern MUTATING_VERB = Pattern.compile(
            "(?i)\\b((?<!\\bfor )(?<!\\bkey )(?:(?-i:UPDATE)|update(?=[^;]*\\bset )"
                    + "|(?<=\" ?)update(?= (?:only )?(?:[\\w.]++(?: (?:as )?\\w++)?)? ?\"))"
                    + "|delete from|merge into|truncate(?: table)?)"
                    + "(?= |(?=\\()(?<=(?-i:UPDATE|TRUNCATE)|delete from|merge into|truncate table|\" ?update|\" ?truncate))");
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
    /** What follows a name that is given a value: an assignment or an append, up to the semicolon outside the literals. */
    private static final String ASSIGNED_OR_APPENDED =
            "\\s*(?:\\+?=(?!=)|\\.\\s*append\\s*\\()((?:\"[^\"]*\"|[^\";])*+);";
    private static final Pattern JAVA_ESCAPE = Pattern.compile("(?s)\\\\(?:u+([0-9a-fA-F]{4})|[0-7]{1,3}|.)");
    private static final Pattern LITERAL = Pattern.compile("\"[^\"]*\"");
    /** A literal, or a name that is neither qualified, called nor assigned. */
    private static final Pattern LITERAL_OR_NAME = Pattern.compile(
            "\"[^\"]*\"|(?<![\\w.])[A-Za-z_]\\w*+(?!\\s*\\()(?!\\s*=[^=])");
    private static final Pattern CONCATENATION = Pattern.compile("\"\\s*\\+\\s*\"");
    /** A quoted value, a comment to the end of the line, or the start of a block comment. */
    private static final Pattern SQL_TEXT_OR_COMMENT = Pattern.compile("'[^']*'|--[^\\n\\r]*|/\\*");
    private static final Pattern COMMENT_MARK = Pattern.compile("/\\*|\\*/");
    private static final Pattern NOT_ON_TABLES = Pattern.compile("^(?:schema|sequence|database|function|all) ");
    private static final Pattern COMMENTS = Pattern.compile("/\\*[\\s\\S]*?\\*/|//[^\\n]*");
    private static final Pattern INCLUDE_CALL = Pattern.compile("\\binclude\\s*\\(([^)]*)\\)");
    private static final Pattern QUOTED_MODULE = Pattern.compile("\"([^\"]+)\"");

    /** @param table the append-only table, or the expression that names a table the scan cannot read */
    record Mutation(String verb, String table) {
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
        StringBuilder kept = new StringBuilder();
        Matcher part = SQL_TEXT_OR_COMMENT.matcher(sql);
        int from = 0;
        while (part.find(from)) {
            kept.append(sql, from, part.start());
            from = part.end();
            if (part.group().startsWith("'")) {
                kept.append(part.group().replace(';', ' '));
            } else if (part.group().startsWith("-")) {
                kept.append(' ');
            } else {
                int end = blockCommentEnd(sql, from);
                kept.append(end < 0 ? part.group() : " ");
                from = end < 0 ? from : end;
            }
        }
        return kept.append(sql.substring(from)).toString();
    }

    /** The place behind the block comment that is open at {@code from}, or -1; PostgreSQL nests block comments. */
    private static int blockCommentEnd(String sql, int from) {
        Matcher mark = COMMENT_MARK.matcher(sql);
        int depth = 1;
        for (boolean found = mark.find(from); found; found = mark.find()) {
            depth += mark.group().startsWith("/") ? 1 : -1;
            if (depth == 0) {
                return mark.end();
            }
        }
        return -1;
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
        long quotes = 0;
        for (String insert : text.split("(?i)(?=\\binsert into )")) {
            // a part that starts inside a literal gets its opening quote back, so that the names behind it are read as code
            String code = quotes % 2 == 0 ? insert : "\"" + insert;
            quotes += insert.chars().filter(c -> c == '"').count();
            Matcher into = INSERT.matcher(insert);
            if (into.find() && CONFLICT_UPDATE.matcher(insert + " " + namedValues(code, text)).find()) {
                addForbidden(mutated, "UPSERT", into.group(1), into.group(2), appendOnlyTables);
            }
        }
        Matcher upsert = GENERATE_UPSERT_CALL.matcher(text);
        while (upsert.find()) {
            addForbidden(mutated, "UPSERT", upsert.group(1), upsert.group(2), appendOnlyTables);
        }
        return List.copyOf(mutated);
    }

    /**
     * What the source gives to the names that stand behind an INSERT, however they are declared and wherever: a conflict clause
     * may wait in a local variable.
     */
    private static String namedValues(String insert, String text) {
        StringBuilder values = new StringBuilder();
        Set<String> read = new HashSet<>();
        for (String name : namesIn(insert)) {
            if (read.add(name)) {
                values.append(valueOf(name, text, read));
            }
        }
        return values.toString();
    }

    /**
     * All that the source gives to the name, in the order of the source. A name inside such a value is replaced by its own value
     * in its place, so that the words of a statement keep their order; each name is replaced once. A value that is an INSERT of
     * its own is read as its own statement.
     */
    private static String valueOf(String name, String text, Set<String> read) {
        StringBuilder values = new StringBuilder();
        Matcher value = Pattern.compile("(?<![\\w.])" + name + ASSIGNED_OR_APPENDED).matcher(text);
        while (value.find()) {
            String given = value.group(1);
            if (!INSERT.matcher(given).find()) {
                values.append(LITERAL_OR_NAME.matcher(given).replaceAll(part -> Matcher.quoteReplacement(
                        part.group().startsWith("\"") || !read.add(part.group())
                                ? part.group() : valueOf(part.group(), text, read))));
            }
        }
        return values.toString();
    }

    private static List<String> namesIn(String code) {
        return LITERAL_OR_NAME.matcher(code).results().map(MatchResult::group).filter(part -> !part.startsWith("\"")).toList();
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
    @DisplayName("The main code of every module never issues UPDATE or DELETE on append-only tables derived from dml-grants.sql")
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
            Path sources = root.resolve(module).resolve("src/main/java");
            if (Files.isDirectory(sources)) {
                mainJava.addAll(SourceRules.javaFiles(sources));
            }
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

    private static final Pattern GRANT = Pattern.compile("GRANT ([A-Z, ]+?) ON (\\w+) TO");
    private static final Pattern KEYED_INSERT_CALL = Pattern.compile("\\bgenerateInsertUnlessKey ?\\( ?\"(\\w+)\"");

    /**
     * The statements of the main code that the application account may not run: an INSERT, UPDATE or DELETE on a table of which
     * the template does not grant that right. A table that the template does not name at all is not judged here.
     */
    static List<String> missingRights(String source, Map<String, Set<String>> rights) {
        List<String> missing = new ArrayList<>();
        for (String verb : List.of("UPDATE", "DELETE")) {
            Set<String> without = new LinkedHashSet<>();
            rights.forEach((table, held) -> {
                if (!held.contains(verb)) {
                    without.add(table);
                }
            });
            for (Mutation mutation : findAppendOnlyMutations(source, without)) {
                // an upsert also changes a row
                boolean asked = verb.equals(mutation.verb()) || "UPDATE".equals(verb) && "UPSERT".equals(mutation.verb());
                if (asked && without.contains(mutation.table())) {
                    missing.add(verb + " on " + mutation.table());
                }
            }
        }
        String text = sqlText(source);
        for (Pattern insert : List.of(INSERT, KEYED_INSERT_CALL)) {
            Matcher into = insert.matcher(text);
            while (into.find()) {
                String table = into.group(1);
                if (table != null && rights.containsKey(table.toLowerCase(Locale.ROOT))
                        && !rights.get(table.toLowerCase(Locale.ROOT)).contains("INSERT")) {
                    missing.add("INSERT on " + table);
                }
            }
        }
        return missing;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-NEW-h3-2")
    @Test
    @DisplayName("every INSERT, UPDATE and DELETE of the main code is on a table of which dml-grants.sql grants that right")
    void everyWriteOfTheMainCodeIsGranted() throws IOException {
        Path root = BuildScriptRulesTest.repoRoot();
        Map<String, Set<String>> rights = new HashMap<>();
        Matcher grant = GRANT.matcher(withoutSqlComments(Files.readString(root.resolve(DML_GRANTS_PATH))));
        while (grant.find()) {
            rights.computeIfAbsent(grant.group(2), _ -> new HashSet<>()).addAll(List.of(grant.group(1).split(", ")));
        }
        assertThat(rights).containsKeys("test_scope_drop", "history");

        List<String> problems = new ArrayList<>();
        for (String module : parseIncludedModules(Files.readString(root.resolve("settings.gradle.kts")))) {
            Path sources = root.resolve(module).resolve("src/main/java");
            if (!Files.isDirectory(sources)) {
                continue;
            }
            for (Path file : SourceRules.javaFiles(sources)) {
                String relative = root.relativize(file).toString().replace('\\', '/');
                // the history of the schema is written by migrate, which runs as the owner of the schema
                if (!SCHEMA_HISTORY_REPO.equals(relative)) {
                    missingRights(Files.readString(file), rights).forEach(right -> problems.add(relative + ": " + right));
                }
            }
        }
        assertThat(problems).isEmpty();
    }

    /** The files of each module that may catch a broad type, tests and fixtures included; each names its reason at the catch. */
    private static final Map<String, Set<String>> BROAD_BOUNDARIES = Map.of(
            "ledger-admin-web", Set.of("UpdateService.java"),
            "ledger-client-commands", Set.of("McpCheckCommand.java"),
            "ledger-command-line", Set.of("OpenApplication.java", "ProgramStart.java"),
            "ledger-database", Set.of("TestDatabase.java"),
            "ledger-mcp-server", Set.of("BoundedStreamableServerTransportProvider.java", "ToolResults.java"),
            "ledger-server-tool", Set.of("HostUpdateApplyService.java", "InstallWorkflow.java", "SystemHostCommands.java"),
            "ledger-system-test", Set.of("PackagedProductSystemTest.java", "SharedInstallation.java"),
            "ledger-test-platform", Set.of("TestDatabases.java"));

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1704")
    @Test
    @DisplayName("Every source set of every module in settings.gradle.kts, the main code and the tests, passes the shared CodingScan string and catch rules")
    void theSourcesOfEveryModulePassCodingScan() throws IOException {
        Path root = BuildScriptRulesTest.repoRoot();
        List<String> problems = new ArrayList<>();
        for (String module : parseIncludedModules(Files.readString(root.resolve("settings.gradle.kts")))) {
            Path[] sources = javaRoots(root.resolve(module));
            assertThat(sources).as("the Java sources of %s", module).isNotEmpty();
            Path main = root.resolve(module).resolve("src/main/java");
            Set<String> boundaries = BROAD_BOUNDARIES.getOrDefault(module, Set.of());
            // the one driver boundary of the product is a package of the database module
            String driverBoundary = "ledger-database".equals(module) ? "driver" : null;
            problems.addAll(CodingScan.catchProblems(boundaries, driverBoundary,
                    Arrays.stream(sources).filter(main::equals).toArray(Path[]::new)));
            problems.addAll(CodingScan.catchProblemsOfTests(boundaries,
                    Arrays.stream(sources).filter(source -> !Objects.equals(main, source)).toArray(Path[]::new)));
            problems.addAll(CodingScan.stringProblems(sources));
        }
        assertThat(problems).isEmpty();
    }

    /** {@code src/<source set>/java} of every source set of the module. */
    private static Path[] javaRoots(Path module) throws IOException {
        try (Stream<Path> sourceSets = Files.list(module.resolve("src"))) {
            return sourceSets.map(sourceSet -> sourceSet.resolve("java")).filter(Files::isDirectory).sorted().toArray(Path[]::new);
        }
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
                Map.entry("b.generateUpsert(\"ledger.test_result\", COLUMNS, KEY, UPDATED)", new Mutation("UPSERT", "test_result")),
                Map.entry("DELETE FROM(history)", new Mutation("DELETE", "history")),
                Map.entry("UPDATE(history) SET x=1", new Mutation("UPDATE", "history")),
                Map.entry("sql(\"update(history) set x = 1\")", new Mutation("UPDATE", "history")),
                Map.entry("sb.append(\"update history h \"); sb.append(\"set x = 1\");", new Mutation("UPDATE", "history")),
                Map.entry("MERGE INTO(history) t USING s ON t.id = s.id", new Mutation("MERGE", "history")),
                Map.entry("sql(\"truncate(history)\")", new Mutation("TRUNCATE", "history")),
                Map.entry("sql(\"DELETE /* outer /* inner */ */ FROM history\")", new Mutation("DELETE", "history")));

        assertThat(forms).allSatisfy((source, mutation) ->
                assertThat(findAppendOnlyMutations(source, appendOnly)).containsExactly(mutation));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7024")
    @Test
    @DisplayName("Negative control: a table of a list, behind any white space of Java, or in a clause appended later is found")
    void aTableIsFoundWhereverTheStatementHidesIt() {
        Set<String> appendOnly = Set.of("history");

        assertThat(List.of("TRUNCATE task, history", "TRUNCATE TABLE task, history", "TRUNCATE ONLY task, ledger.history",
                "TRUNCATE task *, ONLY (issue), history CASCADE", "TRUNCATE(task),history", "TRUNCATE TABLE(task),history"))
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
        assertThat(List.of("String tail = \" ON CONFLICT (id) DO UPDATE SET x = 1\"; "
                        + "sql(\"INSERT INTO history (id) VALUES (1)\" + tail); log(\"done\");",
                "var head = \" ON CONFLICT (id) \"; var tail = head + \"DO UPDATE SET x = 1\"; "
                        + "sb.append(\"INSERT INTO history (id) VALUES (1)\").append(tail);"))
                .allSatisfy(source -> assertThat(findAppendOnlyMutations(source, appendOnly))
                        .containsExactly(new Mutation("UPSERT", "history")));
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
        assertThat(findAppendOnlyMutations(
                "StringBuilder sb = new StringBuilder(\"update \"); sb.append(\"history\"); sb.append(\" set x = 1\");",
                Set.of("history")))
                .singleElement().extracting(Mutation::verb).isEqualTo("UPDATE");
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
                "throw new IllegalStateException(\"remove the other one and run the update again.\");",
                "public String generateUpsert(String table, List<String> columns) { return null; }",
                "repository.update(history); audit.add(truncate(history)); set.add(history);",
                "String tail = \" RETURNING id\"; sql(\"INSERT INTO history (id) VALUES (1)\" + tail);",
                "String tail = \" ON CONFLICT (id) DO UPDATE SET n = 1\"; sql(\"INSERT INTO task (id) VALUES (1)\" + tail);"))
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
    @DisplayName("Negative control: append-only SQL scan catches test_completion_waiver and owner_audit mutations")
    void negativeControlsCatchAppendOnlyMutations() throws IOException {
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
    }
}
