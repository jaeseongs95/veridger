// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.veridger.database.repository.SqlBuilder;
import org.veridger.database.support.DdlModel;
import org.veridger.database.support.JavaSource;
import org.veridger.database.support.SqlText;
import org.veridger.database.support.SqlText.Banned;
import org.veridger.database.support.SqlText.Group;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/** ANSI-001 to ANSI-015 and ARC-012 (text part): static checks of every SQL file and SQL string. */
@VeridgerKind("UNIT")
class AnsiRulesTest {

    private static final Path MAIN_JAVA = Path.of("src", "main", "java");
    private static final Path REPOSITORY = MAIN_JAVA.resolve("org/veridger/database/repository");
    private static final Path SCHEMA = Path.of("src", "main", "resources", "db");
    private static final Path TEMPLATES = Path.of("src", "main", "resources", "db-templates");
    /** The one class of the repository package that renders the row limit of each database product. */
    private static final String SQL_BUILDER = "SqlBuilder.java";

    /** Reserved words of SQL:2003 and PostgreSQL that an identifier must not be (AT and SCOPE too: F10, no allow-list). */
    private static final Set<String> RESERVED = Set.of("condition", "release", "user", "type", "value", "key", "order",
            "group", "table", "column", "select", "from", "where", "check", "default", "primary", "references",
            "unique", "index", "constraint", "all", "any", "as", "case", "end", "in", "is", "not", "null", "or", "and",
            "like", "limit", "offset", "window", "year", "month", "day", "hour", "minute", "second", "row", "rows",
            "true", "false", "to", "on", "using", "when", "with",
            "at", "scope");
    private static final Pattern IDENTIFIER = Pattern.compile("[a-z][a-z0-9_]*");
    private static final Pattern WHITESPACE = Pattern.compile("\\s+");
    private static final Pattern ADJOINING_LITERALS = Pattern.compile("\"\\s*\\+\\s*\"");
    private static final Pattern PLAIN_COLUMN_TYPE = Pattern.compile(
            "VARCHAR\\(\\d+\\)|TEXT|INTEGER|BIGINT|TIMESTAMP|DECIMAL(\\(\\d+,\\d+\\))?");
    private static final Pattern MIGRATION_FILE_NAME = Pattern.compile("V[1-9][0-9]*__[a-z0-9_]+\\.sql");
    /** {@code ALTER TABLE <table> <action> <name> <rest>} (ANSI-015). */
    private static final Pattern ALTER_TABLE = Pattern.compile("(?is)ALTER\\s+TABLE\\s+(?<table>\\w+)\\s+"
            + "(?<action>ADD\\s+COLUMN|ALTER\\s+COLUMN|DROP\\s+COLUMN|ADD\\s+CONSTRAINT|DROP\\s+CONSTRAINT)\\s+(?<name>\\w+)\\s*"
            + "(?<rest>.*)");
    /** The change of the type of a column, as SQL:2003 writes it. */
    private static final Pattern NEW_COLUMN_TYPE = Pattern.compile(
            "(?i)SET\\s+DATA\\s+TYPE\\s+(VARCHAR\\(\\d+\\)|TEXT|INTEGER|BIGINT|TIMESTAMP|DECIMAL(\\(\\d+,\\d+\\))?)");
    /** What a schema file takes away: a table or an index, by its plain name (ANSI-003). */
    private static final Pattern DROP = Pattern.compile("(?i)DROP\\s+(TABLE|INDEX)\\s+(?<name>[a-z][a-z0-9_]{0,29})");
    /** A plain column type, then the options (default, NOT NULL) of the column. */
    private static final Pattern COLUMN_DEFINITION = Pattern.compile(
            "(?is)(VARCHAR\\(\\d+\\)|TEXT|INTEGER|BIGINT|TIMESTAMP|DECIMAL(\\(\\d+,\\d+\\))?)(\\s.*)?");
    private static final Pattern CHECK_DEFINITION = Pattern.compile("(?is)CHECK\\s*\\(.*\\)");
    private static final Pattern UNIQUE_DEFINITION =
            Pattern.compile("(?is)UNIQUE\\s*\\(\\s*[a-z][a-z0-9_]*(\\s*,\\s*[a-z][a-z0-9_]*)*\\s*\\)");
    private static final Pattern FOREIGN_KEY_DEFINITION = Pattern.compile(
            "(?is)FOREIGN\\s+KEY\\s*\\(\\s*[a-z][a-z0-9_]*(\\s*,\\s*[a-z][a-z0-9_]*)*\\s*\\)\\s+"
                    + "REFERENCES\\s+[a-z][a-z0-9_]*\\s*\\(\\s*[a-z][a-z0-9_]*(\\s*,\\s*[a-z][a-z0-9_]*)*\\s*\\)");
    /** What may follow the name in an {@code ALTER TABLE}, by its action; a drop has nothing there. */
    private static final Map<String, Predicate<String>> PLAIN_REST = Map.of(
            "ADD COLUMN", COLUMN_DEFINITION.asMatchPredicate(),
            "ALTER COLUMN", NEW_COLUMN_TYPE.asMatchPredicate(),
            "ADD CONSTRAINT", AnsiRulesTest::isPlainConstraint);

    private static String read(Path file) {
        try {
            return Files.readString(file);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static List<Path> files(Path directory, String glob) {
        try (Stream<Path> walk = Files.walk(directory)) {
            return walk.filter(Files::isRegularFile).filter(p -> p.getFileName().toString().matches(glob)).sorted()
                    .toList();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static SqlText schemaFile(Path file) {
        return new SqlText(file.getFileName().toString(), read(file).replace(SqlBuilder.LONG_TEXT_PLACEHOLDER, "TEXT"));
    }

    /** All string literals and text blocks of a Java source file, joined ones as one (separated by {@code ;}). */
    private static SqlText javaLiterals(Path file) {
        return javaLiterals(file.getFileName().toString(), read(file));
    }

    private static SqlText javaLiterals(String name, String source) {
        return new SqlText(name, new JavaSource(source).strings());
    }

    /** Read once: nearly every rule goes over all of them. */
    private static final List<SqlText> SCHEMA_FILES = files(SCHEMA, "V\\d+__.*\\.sql").stream().map(AnsiRulesTest::schemaFile).toList();
    private static final List<SqlText> REPOSITORY_SOURCES = files(REPOSITORY, ".*\\.java").stream().map(AnsiRulesTest::javaLiterals)
            .toList();

    static Stream<SqlText> schemaFiles() {
        return SCHEMA_FILES.stream();
    }

    /** The schema files that create tables (the seed file holds rows only, so it has no identifiers to check). */
    static Stream<SqlText> tableDefiningFiles() {
        return schemaFiles().filter(s -> !DdlModel.parse(s.stripped()).tables().isEmpty());
    }

    static Stream<SqlText> schemaAndTemplateFiles() {
        return Stream.concat(schemaFiles(), files(TEMPLATES, ".*\\.sql").stream().map(AnsiRulesTest::schemaFile));
    }

    static Stream<SqlText> repositorySources() {
        return REPOSITORY_SOURCES.stream();
    }

    /** Everything that holds SQL except the one class that reads the session clock for the UTC guard. */
    static Stream<SqlText> sqlWithoutTheGuard() {
        return Stream.concat(schemaFiles(), repositorySources().filter(s -> !"SessionClockRepository.java".equals(s.name())));
    }

    /**
     * Schema files and the SQL of the repositories, except {@code SqlBuilder} (the row-limit clause, SQB-007) and
     * {@code SchemaPlacementRepository} (PostgreSQL schema placement: {@code pg_has_role}, {@code pg_advisory_xact_lock},
     * {@code ALTER DATABASE ... SET search_path} and {@code set_config}).
     */
    static Stream<SqlText> sqlOfTheApplication() {
        return Stream.concat(schemaFiles(), repositorySources()
                .filter(s -> !SQL_BUILDER.equals(s.name()) && !"SchemaPlacementRepository.java".equals(s.name())));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6450")
    @Test
    @DisplayName("SQB-007 / RUN-031: the row-limit clause of the products is written in SqlBuilder only, no other repository holds one")
    void onlyTheSqlBuilderHoldsRowLimitSyntax() {
        Pattern rowLimit = Pattern.compile("\\b(LIMIT|FETCH|TOP|ROWNUM|OFFSET)\\b", Pattern.CASE_INSENSITIVE);
        assertThat(repositorySources().filter(s -> rowLimit.matcher(s.stripped()).find()).map(SqlText::name))
                .containsExactly(SQL_BUILDER);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6451")
    @Test
    @DisplayName("every repository call to applyLimit supplies an ORDER BY clause and SqlBuilder rejects queries without one")
    void applyLimitAlwaysCarriesOrderBy() {
        Pattern inlineApplyLimit = Pattern.compile("applyLimit\\s*\\(\\s*\"((?:[^\"\\\\]|\\\\.)*)\"\\s*,");
        Pattern orderBy = Pattern.compile("(?is)\\bORDER\\s+BY\\b");
        for (Path file : files(REPOSITORY, ".*\\.java")) {
            if (SQL_BUILDER.equals(file.getFileName().toString())) {
                continue;
            }
            String merged = ADJOINING_LITERALS.matcher(read(file)).replaceAll("");
            Matcher matcher = inlineApplyLimit.matcher(merged);
            while (matcher.find()) {
                assertThat(orderBy.matcher(matcher.group(1)).find())
                        .as("inline SQL passed to applyLimit in %s must include ORDER BY: %s",
                                file.getFileName(), matcher.group(1))
                        .isTrue();
            }
        }
        // a data source of no database: the text is refused before a connection is asked for
        SqlBuilder builder = new SqlBuilder(new DriverManagerDataSource());
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> builder.applyLimit("SELECT 1 FROM history", "1"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6452")
    @ParameterizedTest
    @MethodSource("sqlOfTheApplication")
    @DisplayName("ANSI-001 / RUN-031/002: no vendor syntax and no unused standard syntax (MERGE) in repository SQL and schema files")
    void noVendorSyntax(SqlText sql) {
        if ("V60__test_run_publish_indexes.sql".equals(sql.name())) {
            // a released file does not change: its two partial indexes are the ones that exist, and no other file may add one
            assertThat(sql.findings(Group.VENDOR_SYNTAX, Group.UNUSED_STANDARD_SYNTAX)).as(sql.name()).containsExactly(Banned.PARTIAL_INDEX);
            return;
        }
        assertThat(sql.findings(Group.VENDOR_SYNTAX, Group.UNUSED_STANDARD_SYNTAX)).as(sql.name()).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7551")
    @Test
    @DisplayName("ANSI-001: MERGE and the other banned forms of the SQL standard are not called vendor syntax")
    void standardSyntaxIsNotCalledVendorSyntax() {
        assertThat(new SqlText("x", "MERGE INTO t USING s ON t.a = s.a").findings(Group.VENDOR_SYNTAX)).isEmpty();
        assertThat(Stream.of(Banned.values()).filter(banned -> banned.group() == Group.UNUSED_STANDARD_SYNTAX)).containsExactly(
                Banned.MERGE, Banned.NULLS_NOT_DISTINCT, Banned.TIMESTAMP_LITERAL);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8301")
    @Test
    @DisplayName("ANSI-001: a recursive query and a comparison of row values, which are standard, are allowed; a partial index is not")
    void standardQueriesAreAllowed() {
        for (String standard : List.of("WITH RECURSIVE r (id) AS (SELECT t.id FROM t UNION ALL SELECT t.id FROM t JOIN r ON t.up = r.id) "
                + "SELECT r.id FROM r", "SELECT t.a FROM t WHERE (t.a, t.b) > (:a, :b)")) {
            assertThat(new SqlText("x", standard).findings(Set.of(Group.values()))).as(standard).isEmpty();
        }
        assertThat(new SqlText("x", "CREATE INDEX i ON t (a) WHERE a > 1").findings(Group.VENDOR_SYNTAX))
                .containsExactly(Banned.PARTIAL_INDEX);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6453")
    @ParameterizedTest
    @MethodSource("schemaAndTemplateFiles")
    @DisplayName("ANSI-003/012: schema files hold only tables, indexes, rows (insert, update, delete), table changes and grants")
    void onlyWhitelistedStatements(SqlText sql) {
        assertThat(sql.findings(Group.DDL_OBJECT, Group.SESSION_STATEMENT)).as(sql.name()).isEmpty();
        assertThat(Stream.of(sql.stripped().split(";")).map(String::strip).filter(s -> !s.isEmpty())
                .map(s -> WHITESPACE.split(s)[0].toUpperCase(Locale.ROOT)).collect(java.util.stream.Collectors.toSet()))
                .isSubsetOf("CREATE", "INSERT", "UPDATE", "DELETE", "ALTER", "DROP", "GRANT");
        assertThat(Stream.of(sql.stripped().split(";")).map(String::strip).filter(s -> s.toUpperCase(Locale.ROOT)
                .startsWith("CREATE")).map(s -> WHITESPACE.split(s)[1].toUpperCase(Locale.ROOT)).toList())
                .allMatch(kind -> "TABLE".equals(kind) || "INDEX".equals(kind) || "UNIQUE".equals(kind));
        assertThat(Stream.of(sql.stripped().split(";")).map(String::strip)
                .filter(s -> s.toUpperCase(Locale.ROOT).startsWith("DROP")))
                .allMatch(AnsiRulesTest::isPlainDrop);
    }

    /** A drop of a table or an index under a plain name that is no reserved word, with nothing after the name. */
    private static boolean isPlainDrop(String statement) {
        Matcher drop = DROP.matcher(statement);
        return drop.matches() && !RESERVED.contains(drop.group("name").toLowerCase(Locale.ROOT));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6454")
    @ParameterizedTest
    @MethodSource("schemaFiles")
    @DisplayName("ANSI-015: ALTER TABLE only adds a column of a plain type, gives a column another plain type, adds a constraint of plain clauses, or drops a column or a constraint, under plain names")
    void alterStatements(SqlText sql) {
        List<String> alters = Stream.of(sql.stripped().split(";")).map(String::strip)
                .filter(s -> s.toUpperCase(Locale.ROOT).startsWith("ALTER")).toList();
        assertThat(alters).as(sql.name()).allMatch(AnsiRulesTest::isPlainAlter);
    }

    /** An {@code ALTER TABLE} of one of the allowed actions, under plain names, with nothing but what the action takes. */
    private static boolean isPlainAlter(String alter) {
        Matcher statement = ALTER_TABLE.matcher(alter);
        if (!statement.matches() || !Stream.of(statement.group("table"), statement.group("name"))
                .allMatch(n -> IDENTIFIER.matcher(n).matches() && n.length() <= 30 && !RESERVED.contains(n))) {
            return false;
        }
        String action = WHITESPACE.matcher(statement.group("action")).replaceAll(" ").toUpperCase(Locale.ROOT);
        return PLAIN_REST.getOrDefault(action, String::isEmpty).test(statement.group("rest"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8334")
    @Test
    @DisplayName("ANSI-003/015: a drop or a table change with CASCADE, IF EXISTS, IF NOT EXISTS, USING or a reserved name is refused")
    void vendorClausesAndReservedNamesAreRefused() {
        assertThat(List.of("DROP TABLE t", "DROP INDEX ix_t")).allMatch(AnsiRulesTest::isPlainDrop);
        assertThat(List.of("DROP TABLE t CASCADE", "DROP TABLE IF EXISTS t", "DROP INDEX IF EXISTS ix_t", "DROP TABLE user",
                "DROP INDEX order")).noneMatch(AnsiRulesTest::isPlainDrop);
        assertThat(List.of("ALTER TABLE t DROP COLUMN c", "ALTER TABLE t ALTER COLUMN c SET DATA TYPE TEXT"))
                .allMatch(AnsiRulesTest::isPlainAlter);
        assertThat(List.of("ALTER TABLE t DROP COLUMN c CASCADE", "ALTER TABLE t DROP CONSTRAINT IF EXISTS c",
                "ALTER TABLE t ADD COLUMN IF NOT EXISTS c TEXT", "ALTER TABLE t ALTER COLUMN c SET DATA TYPE TEXT USING c",
                "ALTER TABLE t DROP COLUMN user")).noneMatch(AnsiRulesTest::isPlainAlter);
    }

    private static boolean isPlainConstraint(String definition) {
        return CHECK_DEFINITION.matcher(definition).matches() || UNIQUE_DEFINITION.matcher(definition).matches()
                || FOREIGN_KEY_DEFINITION.matcher(definition).matches();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6455")
    @ParameterizedTest
    @MethodSource("sqlWithoutTheGuard")
    @DisplayName("ANSI-014: no database-side time function or default in SQL (the UTC guard is the one exception)")
    void noDatabaseSideTime(SqlText sql) {
        assertThat(sql.findings(Group.TIME_FUNCTION)).as(sql.name()).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6456")
    @Test
    @DisplayName("ANSI-014: the guard reads the session clock with exactly one statement")
    void theGuardIsTheOnlyReaderOfTheSessionClock() {
        assertThat(javaLiterals(REPOSITORY.resolve("SessionClockRepository.java")).raw())
                .contains("SELECT MAX(LOCALTIMESTAMP) FROM schema_history");
        assertThat(repositorySources().filter(s -> !s.findings(Group.TIME_FUNCTION).isEmpty()).map(SqlText::name))
                .containsExactly("SessionClockRepository.java");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6457")
    @ParameterizedTest
    @MethodSource("tableDefiningFiles")
    @DisplayName("ANSI-005: identifiers are lower case, at most 30 characters, unquoted and not reserved")
    void identifiers(SqlText sql) {
        List<String> names = DdlModel.parse(sql.stripped()).identifiers();
        // a quote inside a text literal or a comment quotes no identifier
        assertThat(sql.stripped()).doesNotContain("\"");
        assertThat(names).isNotEmpty().allMatch(n -> IDENTIFIER.matcher(n).matches() && n.length() <= 30);
        assertThat(names.stream().filter(RESERVED::contains)).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6458")
    @ParameterizedTest
    @MethodSource("schemaFiles")
    @DisplayName("ANSI-006: only VARCHAR, the long text type (the placeholder), INTEGER, BIGINT, TIMESTAMP and DECIMAL columns")
    void columnTypes(SqlText sql) {
        assertThat(DdlModel.parse(sql.stripped()).tables().stream().flatMap(t -> t.columns().stream())
                .map(DdlModel.Column::type)).allMatch(type -> PLAIN_COLUMN_TYPE.matcher(type).matches());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6459")
    @ParameterizedTest
    @MethodSource("schemaFiles")
    @DisplayName("ANSI-007: every column of a key is NOT NULL and an index is a plain list of columns, each of which may be DESC")
    void keys(SqlText sql) {
        DdlModel model = DdlModel.parse(sql.stripped());
        assertThat(model.tables().stream().flatMap(t -> t.constraints().stream()
                .filter(c -> "PRIMARY KEY".equals(c.kind()) || "UNIQUE".equals(c.kind()))
                .flatMap(c -> c.columns().stream().filter(col -> t.columns().stream()
                        .noneMatch(column -> Objects.equals(column.name(), col) && column.notNull())))))
                .as("nullable columns in keys").isEmpty();
        assertThat(model.indexes().stream().flatMap(i -> i.columns().stream())).allMatch(
                c -> IDENTIFIER.matcher(c.endsWith(" DESC") ? c.substring(0, c.length() - " DESC".length()) : c).matches());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6461")
    @Test
    @DisplayName("ANSI-013: one set of files, no per-DBMS variant and no placeholder but the long text type")
    void oneTextForEveryDbms() {
        assertThat(files(SCHEMA, ".*").stream().map(p -> p.getFileName().toString()))
                .allMatch(name -> MIGRATION_FILE_NAME.matcher(name).matches());
        assertThat(schemaFiles().map(s -> s.raw().replace(SqlBuilder.LONG_TEXT_PLACEHOLDER, "")))
                .noneMatch(text -> text.contains("${") || text.toLowerCase(Locale.ROOT).contains("dbms:"));
    }

    /**
     * The expressions of the repositories that stand where a bind parameter belongs and hold no value of a caller, by file: each is
     * the name of a parameter of {@code StateParameters}, a piece of SQL of the same class or the name of an enum constant.
     */
    private static final Map<String, Set<String>> NO_VALUE_OF_A_CALLER = Map.of(
            "AttentionSql.java", Set.of("text(", "entity", "completedState", "completedAt", "kind.name()"),
            "DeliverableQueryRepository.java", Set.of("kind"),
            "MilestoneRepository.java", Set.of("states.done()", "states.unverified()"));

    /** The entry of {@code allowed} that covers {@code expression}: the same text, or the method that it calls. */
    private static Optional<String> entryFor(String expression, Set<String> allowed) {
        return allowed.stream().filter(entry -> expression.equals(entry) || entry.endsWith("(") && expression.startsWith(entry))
                .findFirst();
    }

    private static List<String> pastedValuesOf(String expression) {
        return new JavaSource("class X { static final String IDS = \"x.id IN (%s)\"; String sql = " + expression + "; }").pastedValues();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6462")
    @Test
    @DisplayName("ANSI-009 / RUN-031: values are bind parameters, never pasted into the SQL text")
    void noValueIsPastedIntoSql() {
        assertThat(Stream.of("\"WHERE id = \" + id", "\"WHERE id = '\" + id + \"'\"", "\"WHERE a = 1 \" + \"AND id <> \" + id",
                "\"WHERE id LIKE \" + id", "\"WHERE id IN (\" + id + \")\"", "\"WHERE id = %s\".formatted(id)",
                "String.format(\"FROM %s WHERE a = %s AND id = '%s'\", table, A, id)", "(\"FROM %s \" + JOIN + \"WHERE id = %s\").formatted(T, id)",
                "IDS.formatted(id)", "\"\"\"\n    SELECT a FROM t\n    WHERE id = %s\n    \"\"\".formatted(id)",
                "new StringBuilder(\"SELECT a\").append(\" WHERE id = \").append(id).append(\" AND b = :b\")",
                "sql.append(\" AND id IN (\").append(id).append(\")\")"))
                .allSatisfy(planted -> assertThat(pastedValuesOf(planted)).as(planted).containsExactly("id"));
        assertThat(Stream.of("\"WHERE state = \" + ACTIVE", "\"WHERE state = \" + StateParameters.of(state)",
                "\"WHERE state = '%s'\".formatted(State.ACTIVE.name())", "\"SELECT \" + column + \" FROM \" + table",
                "\"WHERE a.id = \" + table + \".id\"", "\"FROM %s WHERE %s = :id AND a.id = %s.id\".formatted(table, column, table)",
                "\"WHERE id = :id\" /* = */ + ORDER", "sql.append(\" WHERE \").append(column).append(\" = :id\")",
                "sql.append(\"WHERE a.id = \").append(table).append(\".id\")"))
                .allSatisfy(clean -> assertThat(pastedValuesOf(clean)).as(clean).isEmpty());

        Map<String, Set<String>> used = new TreeMap<>();
        List<String> problems = new ArrayList<>();
        for (Path file : files(REPOSITORY, ".*\\.java")) {
            String name = file.getFileName().toString();
            for (String expression : new JavaSource(read(file)).pastedValues()) {
                entryFor(expression, NO_VALUE_OF_A_CALLER.getOrDefault(name, Set.of())).ifPresentOrElse(
                        entry -> used.computeIfAbsent(name, _ -> new HashSet<>()).add(entry),
                        () -> problems.add(name + ": " + expression));
            }
        }
        assertThat(problems).as("values in the text of a statement").isEmpty();
        assertThat(used).as("every allowed expression is still there").isEqualTo(NO_VALUE_OF_A_CALLER);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6463")
    @ParameterizedTest
    @MethodSource("repositorySources")
    @DisplayName("ARC-011 (text part): no statement updates or deletes history rows or the schema history, but the one that turns the own row of an attempt to SUCCEEDED (RUN-011)")
    void noStatementChangesHistory(SqlText sql) {
        // the common form of the migration history: the last statement of an attempt changes its own row (the key of the attempt, the
        // outcome FAILED it was inserted with) and no other; nothing else may update or delete the history
        String own = "UPDATE schema_history SET outcome = :succeeded WHERE version = :version AND attempt = :attempt "
                + "AND outcome = :failed";
        assertThat(sql.raw().toUpperCase(Locale.ROOT).replace(own.toUpperCase(Locale.ROOT), "")).as(sql.name())
                .doesNotContainPattern("(UPDATE|DELETE\\s+FROM|TRUNCATE\\s+TABLE)\\s+(SCHEMA_)?HISTORY\\b");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6464")
    @Test
    @DisplayName("RUN-011 (text part): the history of the migration is changed by one statement only, the update of the own row of an attempt, and never deleted from")
    void theHistoryIsChangedByOneStatement() {
        List<SqlText> all = repositorySources().toList();

        assertThat(all.stream().map(s -> s.raw().toUpperCase(Locale.ROOT)).flatMap(text -> Stream.of(text.split("UPDATE SCHEMA_HISTORY", -1)).skip(1))
                .toList()).as("the statements that update the schema history").hasSize(1).singleElement().asString()
                .startsWith(" SET OUTCOME = :SUCCEEDED WHERE VERSION = :VERSION AND ATTEMPT = :ATTEMPT AND OUTCOME = :FAILED");
        assertThat(all.stream().map(s -> s.raw().toUpperCase(Locale.ROOT))).noneMatch(text -> text.contains("DELETE FROM SCHEMA_HISTORY"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7883")
    @Test
    @DisplayName("no statement writes the end of a row (revoked_at, retired_at) by itself: EndTime does, and never before the beginning of the row")
    void theEndOfARowIsWrittenByEndTime() {
        Pattern assignment = Pattern.compile("(?i)\\b(revoked|retired)_at\\s*=(?!\\s*NULL)");
        assertThat(repositorySources().filter(s -> assignment.matcher(s.stripped()).find()).map(SqlText::name))
                .containsExactly("EndTime.java");
        String endTime = repositorySources().filter(s -> "EndTime.java".equals(s.name())).map(SqlText::stripped)
                .collect(Collectors.joining());
        Pattern neverBefore = Pattern.compile("(?:revoked|retired)_at = CASE WHEN (\\w+) > :at THEN \\1 ELSE :at END(?=;|$)");
        assertThat(neverBefore.matcher(endTime).results().count()).as("the assignments that keep the beginning when it is later")
                .isPositive().isEqualTo(assignment.matcher(endTime).results().count());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6465")
    @ParameterizedTest
    @MethodSource("sqlLiteralsOutsideTheRepositoryPackage")
    @DisplayName("ARC-012 / RUN-031 (text part): SQL strings live only in the repository package")
    void sqlOnlyInTheRepositoryPackage(Path file) {
        assertThat(read(file)).doesNotContainPattern("\"\\s*(SELECT|INSERT INTO|UPDATE|DELETE FROM|CREATE TABLE)\\s");
    }

    static Stream<Path> sqlLiteralsOutsideTheRepositoryPackage() {
        return files(MAIN_JAVA, ".*\\.java").stream().filter(p -> !p.startsWith(REPOSITORY));
    }

    /** A banned construct, a statement that contains it, and the same statement written differently. */
    private record Corpus(Banned banned, String violation) {
        @Override
        public String toString() {
            return banned.name();
        }
    }

    static Stream<Corpus> corpus() {
        return Stream.of(
                new Corpus(Banned.LIMIT, "SELECT 1 FROM t LIMIT 5"),
                new Corpus(Banned.ROWNUM, "SELECT 1 FROM t WHERE ROWNUM < 3"),
                new Corpus(Banned.TOP, "SELECT TOP 3 x FROM t"),
                new Corpus(Banned.ILIKE, "SELECT 1 FROM t WHERE a ILIKE b"),
                new Corpus(Banned.REGEX_OPERATOR, "SELECT 1 FROM t WHERE a ~ b"),
                new Corpus(Banned.CAST_OPERATOR, "SELECT a::text FROM t"),
                new Corpus(Banned.RETURNING, "INSERT INTO t VALUES (1) RETURNING id"),
                new Corpus(Banned.ON_CONFLICT, "INSERT INTO t VALUES (1) ON CONFLICT DO NOTHING"),
                new Corpus(Banned.MERGE, "MERGE INTO t USING s ON t.a = s.a"),
                new Corpus(Banned.ON_DUPLICATE_KEY, "INSERT INTO t VALUES (1) ON DUPLICATE KEY UPDATE a = 1"),
                new Corpus(Banned.FOR_UPDATE_OR_SHARE, "SELECT 1 FROM t FOR UPDATE"),
                new Corpus(Banned.JSON_FUNCTION, "SELECT json_agg(a) FROM t"),
                new Corpus(Banned.ARRAY_FUNCTION, "SELECT unnest(a) FROM t"),
                new Corpus(Banned.NOW_FUNCTION, "SELECT now() FROM t"),
                new Corpus(Banned.UUID_FUNCTION, "SELECT gen_random_uuid() FROM t"),
                new Corpus(Banned.ADVISORY_LOCK, "SELECT pg_advisory_lock(1) FROM t"),
                new Corpus(Banned.SEQUENCE_CALL, "SELECT nextval(s) FROM t"),
                new Corpus(Banned.NULLS_NOT_DISTINCT, "CREATE UNIQUE INDEX i ON t (a) NULLS NOT DISTINCT"),
                new Corpus(Banned.PARTIAL_INDEX, "CREATE INDEX i ON t (a) WHERE a > 1"),
                new Corpus(Banned.TIMESTAMP_LITERAL, "SELECT TIMESTAMP '1970-01-01 00:00:00' FROM t"),
                new Corpus(Banned.SELECT_WITHOUT_FROM, "INSERT INTO t (a) SELECT :a WHERE NOT EXISTS (SELECT 1 FROM t)"),
                new Corpus(Banned.TRIGGER, "CREATE TRIGGER x BEFORE UPDATE ON t"),
                new Corpus(Banned.PROCEDURE, "CREATE PROCEDURE p() BEGIN END"),
                new Corpus(Banned.FUNCTION, "CREATE FUNCTION f() RETURNS int"),
                new Corpus(Banned.VIEW, "CREATE VIEW v AS SELECT 1 FROM t"),
                new Corpus(Banned.SEQUENCE, "CREATE SEQUENCE s"),
                new Corpus(Banned.EXTENSION, "CREATE EXTENSION pgcrypto"),
                new Corpus(Banned.ROLE, "CREATE ROLE r"),
                new Corpus(Banned.IDENTITY, "CREATE TABLE t (id BIGINT GENERATED ALWAYS AS IDENTITY)"),
                new Corpus(Banned.DO_BLOCK, "DO $$ BEGIN END $$"),
                new Corpus(Banned.SET_STATEMENT, "SET search_path = x"),
                new Corpus(Banned.SET_STATEMENT, "SELECT 1 FROM t; SET search_path = x"),
                new Corpus(Banned.ALTER_SESSION, "ALTER SESSION SET x = 1"),
                new Corpus(Banned.PRAGMA, "PRAGMA foreign_keys = ON"),
                new Corpus(Banned.COMMENT_ON, "COMMENT ON TABLE t IS 'x'"),
                new Corpus(Banned.CURRENT_TIME_FUNCTION, "SELECT CURRENT_TIMESTAMP FROM t"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6466")
    @ParameterizedTest
    @MethodSource("corpus")
    @DisplayName("ANSI-010: the checker reports a real use, in any case and over several lines")
    void checkerFindsTheRealUse(Corpus sample) {
        Set<Group> everything = Set.of(Group.values());
        assertThat(new SqlText("x", sample.violation()).findings(everything)).contains(sample.banned());
        assertThat(new SqlText("x", sample.violation().toLowerCase(Locale.ROOT)).findings(everything))
                .contains(sample.banned());
        assertThat(new SqlText("x", sample.violation().replace(" ", "\n  ")).findings(everything))
                .contains(sample.banned());
        // the same use in a string and in a text block of a Java source
        for (String literal : List.of("\"" + sample.violation() + "\"", "\"\"\"\n    " + sample.violation() + "\n    \"\"\"")) {
            assertThat(new SqlText("x", new JavaSource("class X { String sql = " + literal + "; }").strings()).findings(everything))
                    .as(literal).contains(sample.banned());
        }
    }

    /** ATA-017: an attachment is written once. No SQL of the product (every module's main sources and the schema files) changes or deletes it. */
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6467")
    @Test
    @DisplayName("ATA-017: no UPDATE or DELETE statement names the tables attachment and attachment_file and no foreign key names them")
    void noStatementChangesOrDeletesAnAttachment() {
        Pattern changes = Pattern.compile("(?i)\\bUPDATE\\s+attachment(_file)?\\b|\\bDELETE\\s+FROM\\s+attachment(_file)?\\b"
                + "|\\bTRUNCATE\\b[^;]*\\battachment(_file)?\\b|\\bREFERENCES\\s+attachment(_file)?\\b");
        // a quote or the start of a comment in one string hides nothing of the strings between it and the next one
        for (List<String> around : List.of(List.of("it's", "'"), List.of("src/*", "*/"))) {
            String planted = "class X { String a = \"%s\"; String b = \"UPDATE attachment SET size_bytes = 0\"; String c = \"%s\"; }"
                    .formatted(around.getFirst(), around.getLast());
            assertThat(changes.matcher(javaLiterals("X.java", planted).stripped()).find()).as(planted).isTrue();
        }
        List<Path> mainSources = mainSourcesOfEveryModule();
        assertThat(mainSources).as("the main sources of the modules were found").hasSizeGreaterThan(10)
                .contains(Path.of("..", "ledger-database", "src", "main", "java"));
        List<SqlText> sources = mainSources.stream().flatMap(dir -> files(dir, ".*\\.java").stream())
                .map(AnsiRulesTest::javaLiterals).toList();
        assertThat(Stream.concat(sources.stream(), schemaFiles()).filter(s -> changes.matcher(s.stripped()).find())
                .map(SqlText::name)).isEmpty();
    }

    /** The main source folders of the modules of the repository, so that a new module is read too. */
    private static List<Path> mainSourcesOfEveryModule() {
        try (Stream<Path> folders = Files.list(Path.of(".."))) {
            return folders.filter(folder -> Files.isRegularFile(folder.resolve("build.gradle.kts")))
                    .map(module -> module.resolve("src").resolve("main").resolve("java")).filter(Files::isDirectory).sorted()
                    .toList();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6468")
    @ParameterizedTest
    @MethodSource("corpus")
    @DisplayName("ANSI-010: the checker ignores the same text in a comment or a string literal")
    void checkerIgnoresCommentsAndLiterals(Corpus sample) {
        Set<Group> everything = Set.of(Group.values());
        String quoted = sample.violation().replace("'", "''");
        assertThat(new SqlText("x", "-- " + sample.violation() + "\nSELECT 1 FROM t").findings(everything)
                .contains(sample.banned())).isFalse();
        assertThat(new SqlText("x", "/* " + sample.violation() + " */ SELECT 1 FROM t").findings(everything)
                .contains(sample.banned())).isFalse();
        assertThat(new SqlText("x", "SELECT '" + quoted + "' FROM t").findings(everything)
                .contains(sample.banned())).isFalse();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6469")
    @ParameterizedTest
    @MethodSource("cleanStatements")
    @DisplayName("ANSI-010: clean SQL has no finding (no false positive on identifiers that contain a banned word)")
    void cleanSqlHasNoFinding(String sql) {
        assertThat(new SqlText("x", sql).findings(Set.of(Group.values()))).isEmpty();
    }

    static Stream<String> cleanStatements() {
        return Stream.of("SELECT limit_value, stop_value FROM desktop WHERE topic = 'top'",
                "SELECT id FROM defect WHERE created_at < :c ORDER BY id",
                "UPDATE project SET next_defect_no = next_defect_no + 1 WHERE code = :c",
                "UPDATE project\nSET next_defect_no = 1\nWHERE code = :c",
                "SELECT note FROM merge_log WHERE returning_flag = 'RETURNING'");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6471")
    @ParameterizedTest
    @EnumSource(Banned.class)
    @DisplayName("ANSI-010: every ban has a sample in the corpus")
    void everyBanIsCovered(Banned banned) {
        assertThat(corpus().map(Corpus::banned)).contains(banned);
    }
}
