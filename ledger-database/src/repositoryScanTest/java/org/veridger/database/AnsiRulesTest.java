// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.veridger.database.repository.SqlBuilder;
import org.veridger.database.support.DdlModel;
import org.veridger.database.support.SqlText;
import org.veridger.database.support.SqlText.Banned;
import org.veridger.database.support.SqlText.Group;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/** ANSI-001 to ANSI-015, REPO-004 and ARC-012 (text part): static checks of every SQL file and SQL string. */
@VeridgerKind("UNIT")
class AnsiRulesTest {

    private static final Logger LOG = LoggerFactory.getLogger(AnsiRulesTest.class);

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
    private static final Pattern FUNCTION_CALL = Pattern.compile(
            "(?i)\\b(?!AND\\b|OR\\b|NOT\\b|IN\\b|CHECK\\b)\\w+\\s*\\(");
    /** {@code ALTER TABLE <table> <action> <name> <rest>} (ANSI-015). */
    private static final Pattern ALTER_TABLE = Pattern.compile("(?is)ALTER\\s+TABLE\\s+(?<table>\\w+)\\s+"
            + "(?<action>ADD\\s+COLUMN|ALTER\\s+COLUMN|DROP\\s+COLUMN|ADD\\s+CONSTRAINT|DROP\\s+CONSTRAINT)\\s+(?<name>\\w+)\\s*"
            + "(?<rest>.*)");
    /** The change of the type of a column, as SQL:2003 writes it. */
    private static final Pattern NEW_COLUMN_TYPE = Pattern.compile(
            "(?i)SET\\s+DATA\\s+TYPE\\s+(VARCHAR\\(\\d+\\)|TEXT|INTEGER|BIGINT|TIMESTAMP|DECIMAL(\\(\\d+,\\d+\\))?)");
    /** What a schema file takes away: a table or an index, by its plain name (ANSI-003). */
    private static final Pattern DROP = Pattern.compile("(?i)DROP\\s+(TABLE|INDEX)\\s+[a-z][a-z0-9_]{0,29}");
    /** A plain column type, then the options (default, NOT NULL) of the column. */
    private static final Pattern COLUMN_DEFINITION = Pattern.compile(
            "(?is)(VARCHAR\\(\\d+\\)|TEXT|INTEGER|BIGINT|TIMESTAMP|DECIMAL(\\(\\d+,\\d+\\))?)(\\s.*)?");
    private static final Pattern CHECK_DEFINITION = Pattern.compile("(?is)CHECK\\s*\\(.*\\)");
    private static final Pattern UNIQUE_DEFINITION =
            Pattern.compile("(?is)UNIQUE\\s*\\(\\s*[a-z][a-z0-9_]*(\\s*,\\s*[a-z][a-z0-9_]*)*\\s*\\)");
    private static final Pattern FOREIGN_KEY_DEFINITION = Pattern.compile(
            "(?is)FOREIGN\\s+KEY\\s*\\(\\s*[a-z][a-z0-9_]*(\\s*,\\s*[a-z][a-z0-9_]*)*\\s*\\)\\s+"
                    + "REFERENCES\\s+[a-z][a-z0-9_]*\\s*\\(\\s*[a-z][a-z0-9_]*(\\s*,\\s*[a-z][a-z0-9_]*)*\\s*\\)");
    private static final Pattern SQL_LITERAL =Pattern.compile("\"((?:[^\"\\\\\\n]|\\\\.)*)\"");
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

    /** All string literals of a Java source file, adjacent literals joined (separated by {@code ;} per literal). */
    private static SqlText javaLiterals(Path file) {
        String merged = ADJOINING_LITERALS.matcher(read(file)).replaceAll("");
        String all = SQL_LITERAL.matcher(merged).results().map(m -> m.group(1).replace("\\\\", "\\")
                .replace("\\\"", "\"")).collect(java.util.stream.Collectors.joining(";\n"));
        return new SqlText(file.getFileName().toString(), all);
    }

    static Stream<SqlText> schemaFiles() {
        return files(SCHEMA, "V\\d+__.*\\.sql").stream().map(AnsiRulesTest::schemaFile);
    }

    /** The schema files that create tables (the seed file holds rows only, so it has no identifiers to check). */
    static Stream<SqlText> tableDefiningFiles() {
        return schemaFiles().filter(s -> !DdlModel.parse(s.stripped()).tables().isEmpty());
    }

    static Stream<SqlText> schemaAndTemplateFiles() {
        return Stream.concat(schemaFiles(), files(TEMPLATES, ".*\\.sql").stream().map(AnsiRulesTest::schemaFile));
    }

    static Stream<SqlText> repositorySources() {
        return files(REPOSITORY, ".*\\.java").stream().map(AnsiRulesTest::javaLiterals);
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
            // PostgreSQL 18 is the sole supported database (docs/compatibility.md); V60 uses partial indexes for ordered top-N flaky window scans.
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
                Banned.MERGE, Banned.WITH_RECURSIVE, Banned.NULLS_NOT_DISTINCT, Banned.ROW_VALUE_COMPARISON,
                Banned.TIMESTAMP_LITERAL);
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
                .allMatch(s -> DROP.matcher(s).matches());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6454")
    @ParameterizedTest
    @MethodSource("schemaFiles")
    @DisplayName("ANSI-015: ALTER TABLE only adds a column of a plain type, gives a column another plain type, adds a constraint of plain clauses, or drops a column or a constraint, under plain names")
    void alterStatements(SqlText sql) {
        List<String> alters = Stream.of(sql.stripped().split(";")).map(String::strip)
                .filter(s -> s.toUpperCase(Locale.ROOT).startsWith("ALTER")).toList();
        for (String alter : alters) {
            Matcher statement = ALTER_TABLE.matcher(alter);
            assertThat(statement.matches()).as(sql.name() + ": " + alter).isTrue();
            assertThat(Stream.of(statement.group("table"), statement.group("name")))
                    .as(sql.name() + ": the names of " + alter)
                    .allMatch(n -> IDENTIFIER.matcher(n).matches() && n.length() <= 30 && !RESERVED.contains(n));
            String action = WHITESPACE.matcher(statement.group("action")).replaceAll(" ").toUpperCase(Locale.ROOT);
            String rest = statement.group("rest");
            assertThat(PLAIN_REST.getOrDefault(action, String::isEmpty).test(rest)).as(alter).isTrue();
        }
    }

    private static boolean isPlainConstraint(String definition) {
        if (CHECK_DEFINITION.matcher(definition).matches()) {
            return !FUNCTION_CALL.matcher(definition).find() && !definition.contains("~");
        }
        return UNIQUE_DEFINITION.matcher(definition).matches() || FOREIGN_KEY_DEFINITION.matcher(definition).matches();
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

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6460")
    @ParameterizedTest
    @MethodSource("schemaFiles")
    @DisplayName("ANSI-008 / REPO-004: CHECK clauses use only lists, comparisons and NULL tests")
    void checks(SqlText sql) {
        assertThat(DdlModel.parse(sql.stripped()).tables().stream().flatMap(t -> t.constraints().stream())
                .filter(c -> "CHECK".equals(c.kind())).map(DdlModel.Constraint::body))
                .noneMatch(body -> FUNCTION_CALL.matcher(body).find() || body.contains("~"));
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

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6462")
    @ParameterizedTest
    @MethodSource("repositorySources")
    @DisplayName("ANSI-009 / RUN-031: values are bind parameters, never pasted into the SQL text")
    void noValueIsPastedIntoSql(SqlText sql) {
        assertThat(read(REPOSITORY.resolve(sql.name()))).as(sql.name())
                .doesNotContainPattern("'\"\\s*\\+\\s*\\w");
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
                new Corpus(Banned.WITH_RECURSIVE, "WITH RECURSIVE r AS (SELECT 1 FROM t) SELECT * FROM r"),
                new Corpus(Banned.JSON_FUNCTION, "SELECT json_agg(a) FROM t"),
                new Corpus(Banned.ARRAY_FUNCTION, "SELECT unnest(a) FROM t"),
                new Corpus(Banned.NOW_FUNCTION, "SELECT now() FROM t"),
                new Corpus(Banned.UUID_FUNCTION, "SELECT gen_random_uuid() FROM t"),
                new Corpus(Banned.ADVISORY_LOCK, "SELECT pg_advisory_lock(1) FROM t"),
                new Corpus(Banned.SEQUENCE_CALL, "SELECT nextval(s) FROM t"),
                new Corpus(Banned.NULLS_NOT_DISTINCT, "CREATE UNIQUE INDEX i ON t (a) NULLS NOT DISTINCT"),
                new Corpus(Banned.ROW_VALUE_COMPARISON, "SELECT 1 FROM t WHERE (a, b) < (1, 2)"),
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
    }

    /** ATA-017: an attachment is written once. No SQL of the product (every module's main sources and the schema files) changes or deletes it. */
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6467")
    @Test
    @DisplayName("ATA-017: no UPDATE or DELETE statement names the tables attachment and attachment_file and no foreign key names them")
    void noStatementChangesOrDeletesAnAttachment() {
        Pattern changes = Pattern.compile("(?i)\\bUPDATE\\s+attachment(_file)?\\b|\\bDELETE\\s+FROM\\s+attachment(_file)?\\b"
                + "|\\bTRUNCATE\\b[^;]*\\battachment(_file)?\\b|\\bREFERENCES\\s+attachment(_file)?\\b");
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
                "SELECT note FROM merge_log WHERE returning_flag = 'RETURNING'");
    }


    /** A construct that is proposed as a ban but not ratified yet (ANSI-011), how it is found, and a sample. */
    private record Candidate(String name, Predicate<String> foundIn, String sample) {
        @Override
        public String toString() {
            return name;
        }

        static Candidate pattern(String name, String regex, String sample) {
            Pattern pattern = Pattern.compile(regex, Pattern.CASE_INSENSITIVE);
            return new Candidate(name, text -> pattern.matcher(text).find(), sample);
        }
    }

    private static final Pattern LIKE_WORD = Pattern.compile("\\bLIKE\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern ESCAPE_WORD = Pattern.compile("\\bESCAPE\\b", Pattern.CASE_INSENSITIVE);

    private static long count(Pattern pattern, String text) {
        return pattern.matcher(text).results().count();
    }

    static Stream<Candidate> candidates() {
        return Stream.of(
                Candidate.pattern("FETCH FIRST", "\\bFETCH\\s+(FIRST|NEXT)\\b", "SELECT a FROM t FETCH FIRST 3 ROWS ONLY"),
                Candidate.pattern("OFFSET", "\\bOFFSET\\b", "SELECT a FROM t OFFSET 3"),
                Candidate.pattern("|| concatenation", "\\|\\|", "SELECT a || b FROM t"),
                Candidate.pattern("database-side time", "\\b(CURRENT_TIMESTAMP|SYSDATE|GETDATE)\\b",
                        "SELECT CURRENT_TIMESTAMP FROM t"),
                Candidate.pattern("LENGTH()", "\\bLENGTH\\s*\\(", "SELECT LENGTH(a) FROM t"),
                new Candidate("LIKE without ESCAPE", text -> count(LIKE_WORD, text) > count(ESCAPE_WORD, text),
                        "SELECT a FROM t WHERE a LIKE 'x%'"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6470")
    @ParameterizedTest
    @MethodSource("candidates")
    @DisplayName("ANSI-011: candidate additional bans are reported as warnings and do not fail the build")
    void candidateBansAreWarningsNotFailures(Candidate candidate) {
        assertThat(candidate.foundIn().test(new SqlText("sample", candidate.sample()).stripped()))
                .as("the check finds its own sample").isTrue();
        sqlOfTheApplication().filter(sql -> candidate.foundIn().test(sql.stripped()))
                .forEach(sql -> LOG.warn("ANSI-011 candidate ban '{}' is used in {}", candidate.name(), sql.name()));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6471")
    @ParameterizedTest
    @EnumSource(Banned.class)
    @DisplayName("ANSI-010: every ban has a sample in the corpus")
    void everyBanIsCovered(Banned banned) {
        assertThat(corpus().map(Corpus::banned)).contains(banned);
    }
}
