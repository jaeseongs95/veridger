// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.awaitility.Awaitility.await;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BrokenBarrierException;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Stream;
import javax.sql.DataSource;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.veridger.database.repository.DatabaseEncodingRepository;
import org.veridger.database.repository.DatabaseEncodingRepository.EncodingProbe;
import org.veridger.database.repository.SchemaHistoryRepository;
import org.veridger.database.repository.SchemaHistoryRepository.Outcome;
import org.veridger.database.repository.SchemaHistoryRepository.Row;
import org.veridger.database.repository.SqlBuilder;
import org.veridger.database.schema.DatabaseEncoding;
import org.veridger.database.schema.MigrationFile;
import org.veridger.database.support.SchemaFiles;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;
import org.veridger.database.schema.SchemaMigrator;
import org.veridger.database.schema.SchemaProperties;
import org.veridger.database.schema.SchemaVerifier;
import org.veridger.database.support.Databases;
import org.veridger.database.support.LedgerDatabaseExtension;
import org.veridger.database.support.Parallel;
import org.veridger.database.support.ReportingDataSource;
import org.veridger.database.support.TestClock;
import org.veridger.domain.value.Sha256;
import org.veridger.testing.database.TestDatabase;
import org.veridger.testing.database.TestSchema;
import org.veridger.testing.database.TestSchemaServices;
import org.springframework.beans.factory.BeanCreationException;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DataAccessException;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DelegatingDataSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/** SCH-001 to SCH-011, SCH-015, SCH-020, SCH-021, SCH-034: the schema runner on the PostgreSQL of the test PC, one schema per test. */
@VeridgerKind("INT")
@ExtendWith(LedgerDatabaseExtension.class)
class SchemaMigratorTest {

    private static final Instant T0 = Instant.parse("2026-11-05T10:00:00Z");
    private static final String ONE = "CREATE TABLE code_revision (id INTEGER NOT NULL, revision BIGINT NOT NULL, "
            + "CONSTRAINT pk_code_revision PRIMARY KEY (id));\n";
    private static final String TWO = "CREATE TABLE common_code (code_group VARCHAR(20) NOT NULL, code VARCHAR(32) NOT NULL, "
            + "name_ko VARCHAR(200) NOT NULL, name_en VARCHAR(200) NOT NULL, sort_order INTEGER NOT NULL, "
            + "state VARCHAR(10) NOT NULL, direction VARCHAR(10) DEFAULT 'CANONICAL' NOT NULL, "
            + "version BIGINT DEFAULT 0 NOT NULL, created_by VARCHAR(200) NOT NULL, "
            + "CONSTRAINT pk_common_code PRIMARY KEY (code_group, code));\n";
    private static final String THREE = "CREATE TABLE t_three (id INTEGER NOT NULL, "
            + "CONSTRAINT pk_t_three PRIMARY KEY (id));\n";
    private static final String FOUR = "CREATE TABLE t_four (id INTEGER NOT NULL, "
            + "CONSTRAINT pk_t_four PRIMARY KEY (id));\n";
    private static final String BROKEN_THREE = """
            CREATE TABLE t_half (id INTEGER NOT NULL);
            INSERT INTO no_such_table (id) VALUES (1);
            """;

    @TempDir
    Path temp;

    /** The data source of the schema of this test (every connection uses it); the schema is dropped with {@link Databases}. */
    private DataSource pool;
    private String schema;
    private Databases databases;
    private final TestClock clock = new TestClock(T0);
    private int directories;

    @BeforeEach
    void setUp(Databases fresh) {
        databases = fresh;
        TestSchema created = databases.newSchema();
        schema = created.name();
        pool = created.dataSource();
    }

    /** A directory of schema files, written as UTF-8 exactly as given. */
    private Path files(Map<String, String> content) {
        return SchemaFiles.write(temp.resolve("d" + directories++), content);
    }

    private SchemaProperties props(Path dir, String schema) {
        return new SchemaProperties(dir.toUri().toString(), true, schema);
    }

    private SchemaMigrator migrator(Path dir) {
        return TestSchemaServices.migrator(pool, props(dir, schema), clock);
    }

    private SchemaVerifier verifier(Path dir) {
        return TestSchemaServices.verifier(pool, props(dir, schema));
    }

    private List<Row> history() {
        return TestSchemaServices.history(pool).rows();
    }

    private boolean tableExists(String name) {
        return JdbcClient.create(pool).sql("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = "
                + ":schema AND table_name = :name").param("schema", schema).param("name", name)
                .query(Integer.class).single() > 0;
    }

    private static Sha256 digest(String text) {
        return Sha256.ofText(text.replace("\r\n", "\n"));
    }

    /**
     * The code of the failure is the contract: the call must fail with an InfrastructureException of exactly this code. For a
     * test that also looks at the refusal, {@link #refusedWith} returns it.
     */
    private static void assertRefusedWith(org.assertj.core.api.ThrowableAssert.ThrowingCallable call,
            InfrastructureCode code) {
        assertThat(catchThrowableOfType(InfrastructureException.class, call)).as("an InfrastructureException is thrown")
                .isNotNull().extracting(InfrastructureException::code).isEqualTo(code);
    }

    /** Like {@link #assertRefusedWith}, and returns the refusal for the test to look at. */
    private static InfrastructureException refusedWith(org.assertj.core.api.ThrowableAssert.ThrowingCallable call,
            InfrastructureCode code) {
        InfrastructureException refused = catchThrowableOfType(InfrastructureException.class, call);
        assertThat(refused).as("an InfrastructureException is thrown").isNotNull();
        assertThat(refused.code()).isEqualTo(code);
        return refused;
    }

    private static Row succeeded(int version, int attempt, String file, String text, Instant at) {
        return new Row(version, attempt, file, digest(text), at, Outcome.SUCCEEDED);
    }

    /** A failed attempt of the broken third version, at {@link #T0}. */
    private static Row failedThree(int attempt) {
        return new Row(3, attempt, "V3__three.sql", digest(BROKEN_THREE), T0, Outcome.FAILED);
    }

    private static String resource(String name) {
        try {
            return new ClassPathResource(name, SchemaMigratorTest.class.getClassLoader())
                    .getContentAsString(StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0215")
    @DisplayName("SCH-001: a fresh database gets every real file in order with its digest")
    @Test
    void sch001_aFreshDatabaseGetsEveryRealFileInOrderWithItsDigest() {
        SchemaMigrator real = TestSchemaServices.migrator(pool,
                new SchemaProperties(SchemaProperties.DEFAULT_LOCATION, true, schema), clock);
        var shipped = MigrationFile.load(new PathMatchingResourcePatternResolver(), SchemaProperties.DEFAULT_LOCATION);
        assertThat(shipped).isNotEmpty();
        assertThat(real.migrate()).containsExactlyElementsOf(shipped.stream().map(MigrationFile::version).toList());
        assertThat(history()).isEqualTo(shipped.stream()
                .map(file -> succeeded(file.version(), 1, file.fileName(), file.text(), T0))
                .toList());
        assertThat(tableExists("issue")).isTrue();
        assertThat(tableExists("spec")).isTrue();
        assertThat(tableExists("milestone")).isTrue();
        assertThat(tableExists("milestone_item")).isTrue();
        assertThat(tableExists("project_version")).isFalse();
        assertThat(tableExists("issue_project_version")).isFalse();
        assertThat(tableExists("project_version_item")).isFalse();
        assertThat(tableExists("milestone_archive")).isFalse();
        assertThat(tableExists("ledger_session")).isTrue();
        assertThat(tableExists("session_alias")).isFalse();
        JdbcClient jdbc = JdbcClient.create(pool);
        assertThat(jdbc.sql("""
                SELECT COUNT(*) FROM information_schema.table_constraints
                WHERE table_schema = :schema AND table_name IN ('project_version', 'project_version_item', 'milestone_archive')
                """).param("schema", schema).query(Long.class).single()).isZero();
        assertThat(jdbc.sql("""
                SELECT COUNT(*) FROM information_schema.columns
                WHERE table_schema = :schema AND table_name IN ('project_version', 'project_version_item', 'milestone_archive')
                  AND is_nullable = 'NO'
                """).param("schema", schema).query(Long.class).single()).isZero();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9480")
    @Test
    @DisplayName("a V33 database with a token, an OpenID Connect and a passkey session family and a revoked one migrates to V34: every family keeps its row and has no credential binding, the revoked one keeps its reason, and the new reason SIGN_IN_CHANGED is accepted while an unknown reason is still refused; a full token digest fits, and the policy keeps its lifetime with no salt yet")
    void v33AdminSessionFamiliesMigrateWithoutABindingInV34() {
        var shipped = MigrationFile.load(new PathMatchingResourcePatternResolver(), SchemaProperties.DEFAULT_LOCATION);
        Map<String, String> baseline = new LinkedHashMap<>();
        for (var file : shipped) {
            if (file.version() <= 33) {
                baseline.put(file.fileName(), file.text());
            }
        }
        migrator(files(baseline)).migrate();
        JdbcClient jdbc = JdbcClient.create(pool);
        java.sql.Timestamp ts = java.sql.Timestamp.from(T0);
        java.sql.Timestamp later = java.sql.Timestamp.from(T0.plusSeconds(86_400));
        jdbc.sql("""
                INSERT INTO admin_session_family (family_id, owner_identity, principal_name, sign_in_method, client_family,
                                                  client_hash, created_at, last_seen_at, expires_at, revoked_at, revoked_by,
                                                  revocation_reason)
                VALUES ('f-token', 'token:owner', 'owner', 'TOKEN', 'Chrome / Windows', :hash, :ts, :ts, :later, NULL, NULL, NULL),
                       ('f-oidc', 'oidc:https://idp#s', 'owner', 'OIDC', 'Chrome / Windows', :hash, :ts, :ts, :later, NULL, NULL, NULL),
                       ('f-passkey', 'passkey:owner', 'owner', 'PASSKEY', 'Chrome / Windows', :hash, :ts, :ts, :later, NULL, NULL, NULL),
                       ('f-revoked', 'passkey:owner', 'owner', 'PASSKEY', 'Chrome / Windows', :hash, :ts, :ts, :later, :ts, 'self', 'LOGOUT')
                """).param("hash", "0".repeat(64)).param("ts", ts).param("later", later).update();

        Map<String, String> withV34 = new LinkedHashMap<>(baseline);
        for (var file : shipped) {
            if (file.version() == 34) {
                withV34.put(file.fileName(), file.text());
            }
        }
        migrator(files(withV34)).migrate();

        assertThat(jdbc.sql("""
                SELECT family_id, sign_in_method, credential_binding, revocation_reason FROM admin_session_family
                WHERE family_id LIKE 'f-%' ORDER BY family_id
                """).query((rs, _) -> rs.getString(1) + ":" + rs.getString(2) + ":" + rs.getString(3) + ":"
                        + rs.getString(4)).list())
                .containsExactly("f-oidc:OIDC:null:null", "f-passkey:PASSKEY:null:null", "f-revoked:PASSKEY:null:LOGOUT",
                        "f-token:TOKEN:null:null");
        assertThat(jdbc.sql("""
                UPDATE admin_session_family SET revoked_at = :ts, revoked_by = 'system', revocation_reason = 'SIGN_IN_CHANGED'
                WHERE family_id = 'f-token'
                """).param("ts", ts).update()).isEqualTo(1);
        assertThatThrownBy(() -> jdbc.sql("""
                UPDATE admin_session_family SET revoked_at = :ts, revocation_reason = 'NOT_A_REASON' WHERE family_id = 'f-oidc'
                """).param("ts", ts).update()).isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
        assertThat(jdbc.sql("UPDATE admin_session_family SET credential_binding = :b WHERE family_id = 'f-oidc'")
                .param("b", "pbkdf2-sha256$600000$" + "a".repeat(32) + "$" + "b".repeat(64)).update()).isEqualTo(1);
        assertThat(jdbc.sql("SELECT credential_salt FROM admin_session_policy WHERE id = 1").query(String.class).optional())
                .as("the salt of the installation is made by the server, not by the migration").isEmpty();
        assertThat(jdbc.sql("SELECT ttl_minutes FROM admin_session_policy WHERE id = 1").query(Integer.class).single())
                .isEqualTo(1440);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0222")
    @Test
    void v14BackfillsProjectNamesFromCodesWithoutChangingExistingFields() throws IOException {
        var shipped = MigrationFile.load(new PathMatchingResourcePatternResolver(), SchemaProperties.DEFAULT_LOCATION);
        Map<String, String> throughV13 = new LinkedHashMap<>();
        for (var file : shipped) {
            if (file.version() <= 13) {
                throughV13.put(file.fileName(), file.text());
            }
        }
        Path dir = files(throughV13);
        migrator(dir).migrate();
        JdbcClient jdbc = JdbcClient.create(pool);
        jdbc.sql("INSERT INTO project (id, code, title, next_issue_no, version, created_by) "
                + "VALUES ('old', 'OLD', 'Original description', 7, 2, 'user:owner')").update();
        String v14 = "V14__project_display_name_and_date_indexes.sql";
        Files.writeString(dir.resolve(v14), resource("db/" + v14));
        assertThat(migrator(dir).migrate()).containsExactly(14);
        assertThat(jdbc.sql("SELECT code, title, display_name, next_issue_no, version FROM project WHERE id = 'old'")
                .query().singleRow()).containsEntry("code", "OLD").containsEntry("title", "Original description")
                .containsEntry("display_name", "OLD").containsEntry("next_issue_no", 7L).containsEntry("version", 2L);
    }

    /** (V27): the counters of the upload quota gate start at the sums of the rows of an existing database. */
    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0214")
    @Test
    @DisplayName("V27 starts the counters of the upload quota gate at the sums of the kept files and of the open uploads")
    void v27BackfillsTheQuotaCountersFromTheRowsOfAnExistingDatabase() throws IOException {
        var shipped = MigrationFile.load(new PathMatchingResourcePatternResolver(), SchemaProperties.DEFAULT_LOCATION);
        Map<String, String> throughV26 = new LinkedHashMap<>();
        for (var file : shipped) {
            if (file.version() <= 26) {
                throughV26.put(file.fileName(), file.text());
            }
        }
        Path dir = files(throughV26);
        migrator(dir).migrate();
        JdbcClient jdbc = JdbcClient.create(pool);
        jdbc.sql("INSERT INTO attachment_file (attachment_id, seq, file_name, media_type, size_bytes, content_sha256) VALUES "
                + "('a1', 0, 'a.txt', 'text/plain', 100, '" + "a".repeat(64) + "'), "
                + "('a1', 1, 'b.txt', 'text/plain', 250, '" + "b".repeat(64) + "'), "
                + "('a2', 0, 'c.txt', 'text/plain', 7, '" + "c".repeat(64) + "')").update();
        for (int i = 0; i < 3; i++) {
            String state = i < 2 ? "STAGING" : "COMPLETED";
            jdbc.sql("INSERT INTO upload_staging (id, attachment_id, seq, owner, operation_key, file_name, media_type, declared_size, "
                    + "declared_sha256, received_bytes, stored_bytes, next_sequence, storage_key, key_id, state, expires_at, "
                    + "created_at, updated_at) VALUES (:id, :id, 0, 'claude:a', :id, 'f.txt', 'text/plain', :size, :sha, 0, 0, 0, "
                    + ":key, 'k1', :state, :at, :at, :at)")
                    .param("id", "u" + i).param("size", 1000L * (i + 1)).param("sha", "d".repeat(64))
                    .param("key", String.valueOf(i).repeat(32)).param("state", state)
                    .param("at", java.time.LocalDateTime.of(2026, 11, 1, 0, 0)).update();
        }
        String v27 = "V27__upload_quota_counters.sql";
        Files.writeString(dir.resolve(v27), resource("db/" + v27));

        assertThat(migrator(dir).migrate()).containsExactly(27);

        assertThat(jdbc.sql("SELECT kept_bytes, staging_bytes FROM upload_quota_gate WHERE id = 1").query().singleRow())
                .as("kept: 100 + 250 + 7; open: 1000 + 2000, the finished row of 3000 is not counted")
                .containsEntry("kept_bytes", 357L).containsEntry("staging_bytes", 3000L);
    }

    /** RUN-004: the declaration that the dialect of SqlBuilder gives for the placeholder on the test PostgreSQL holds a long text. */
    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0234")
    @DisplayName("RUN-004: the long text type of the dialect holds a long text")
    @Test
    void run004_theLongTextTypeOfTheDialectHoldsALongText() {
        String type = SqlBuilder.LONG_TEXT_TYPE;
        JdbcClient jdbc = JdbcClient.create(pool);
        jdbc.sql("CREATE TABLE request_receipt (operation_key VARCHAR(128) NOT NULL, operation VARCHAR(20) NOT NULL, "
                + "payload_sha256 VARCHAR(64) NOT NULL, author_id VARCHAR(200) NOT NULL, login VARCHAR(63) NOT NULL, "
                + "response " + type + ", created_at TIMESTAMP NOT NULL, "
                + "CONSTRAINT pk_request_receipt PRIMARY KEY (author_id, operation_key))").update();
        // 40000 characters of mixed Korean and ASCII text
        String text = "긴 text 글 ".repeat(5_715).substring(0, 40_000);
        assertThat(text).hasSize(40_000);
        assertThat(type).as("the declaration of the PostgreSQL dialect").isEqualTo("TEXT");

        jdbc.sql("INSERT INTO request_receipt (operation_key, operation, payload_sha256, author_id, login, response, created_at) "
                + "VALUES ('k1', 'SAVE', '" + "a".repeat(64) + "', 'test:a', 'test', :body, CURRENT_TIMESTAMP)")
                .param("body", text).update();

        assertThat(jdbc.sql("SELECT response FROM request_receipt WHERE author_id = 'test:a' AND operation_key = 'k1'")
                .query(String.class).single()).isEqualTo(text);
        jdbc.sql("DROP TABLE request_receipt").update();
        // and the files are applied with it: the placeholder is gone from the DDL that ran, and a long text fits the real columns
        Path dir = files(Map.of("V1__long.sql",
                "CREATE TABLE request_receipt (operation_key VARCHAR(128) NOT NULL, operation VARCHAR(20) NOT NULL, "
                        + "payload_sha256 VARCHAR(64) NOT NULL, author_id VARCHAR(200) NOT NULL, login VARCHAR(63) NOT NULL, "
                        + "response ${long_text}, created_at TIMESTAMP NOT NULL, "
                        + "CONSTRAINT pk_request_receipt PRIMARY KEY (author_id, operation_key));\n"));
        assertThat(migrator(dir).migrate()).containsExactly(1);
        jdbc.sql("INSERT INTO request_receipt (operation_key, operation, payload_sha256, author_id, login, response, created_at) "
                + "VALUES ('k1', 'SAVE', '" + "a".repeat(64) + "', 'test:a', 'test', :body, CURRENT_TIMESTAMP)")
                .param("body", text).update();
        assertThat(jdbc.sql("SELECT LENGTH(response) FROM request_receipt WHERE author_id = 'test:a' AND operation_key = 'k1'")
                .query(Integer.class).single()).isEqualTo(40_000);
        jdbc.sql("INSERT INTO request_receipt (operation_key, operation, payload_sha256, author_id, login, response, created_at) "
                + "VALUES ('k2', 'SAVE', '" + "a".repeat(64) + "', 'test:a', 'test', :body, CURRENT_TIMESTAMP)")
                .param("body", text).update();
        assertThat(jdbc.sql("SELECT response FROM request_receipt WHERE author_id = 'test:a' AND operation_key = 'k2'")
                .query(String.class).single()).isEqualTo(text);
    }

    /**
     * RUN-022: the dialect is asked before any statement that changes the database. The builder of the migrator reports a product
     * that has no dialect (the database itself is the test PostgreSQL), and the migrator names a schema to create: it is refused with
     * DATABASE_PRODUCT_UNSUPPORTED and neither that schema nor the history table exists after that.
     */
    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0230")
    @DisplayName("RUN-022: a product without a dialect is refused before any schema or table is made")
    @Test
    void run022_aProductWithoutADialectIsRefusedBeforeAnySchemaOrTableIsMade() throws SQLException {
        DataSource derby = ReportingDataSource.of("Apache Derby").source();
        Path dir = files(Map.of("V1__one.sql", ONE));
        String named = "lt4_no_dialect";
        SchemaMigrator refusing = TestSchemaServices.migrator(pool, props(dir, named), clock, new SqlBuilder(derby));

        assertRefusedWith(refusing::migrate, InfrastructureCode.DATABASE_PRODUCT_UNSUPPORTED);

        SchemaHistoryRepository repository = TestSchemaServices.history(pool);
        assertThat(repository.schemaExists(named)).as("the named schema is not created").isFalse();
        assertThat(repository.tableExists()).as("the history table is not created").isFalse();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0218")
    @DisplayName("SCH-002: a second run does nothing")
    @Test
    void sch002_aSecondRunDoesNothing() {
        Path dir = files(Map.of("V1__one.sql", ONE, "V2__two.sql", TWO));
        assertThat(migrator(dir).migrate()).containsExactly(1, 2);
        List<Row> before = history();
        assertThat(migrator(dir).migrate()).isEmpty();
        assertThat(history()).isEqualTo(before);
        verifier(dir).verify();
    }

    /**
     * RUN-011: one attempt is one transaction that starts with its own row (FAILED, the claim) and ends when that one row becomes
     * SUCCEEDED. The file reads the history from inside its own transaction: it sees its claim as FAILED, and the version before it
     * already SUCCEEDED; after the commit both are SUCCEEDED, and no other row was touched.
     */
    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0235")
    @Test
    void run011_theFirstStatementClaimsTheAttemptAndTheLastOneTurnsThatRowToSucceeded() {
        String seeing = """
                CREATE TABLE request_receipt (operation_key VARCHAR(128) NOT NULL, operation VARCHAR(20) NOT NULL, \
                payload_sha256 VARCHAR(64) NOT NULL, author_id VARCHAR(200) NOT NULL, login VARCHAR(63) NOT NULL, \
                response VARCHAR(200), created_at TIMESTAMP NOT NULL, \
                CONSTRAINT pk_request_receipt PRIMARY KEY (author_id, operation_key));
                INSERT INTO request_receipt (operation_key, operation, payload_sha256, author_id, login, response, created_at) \
                SELECT 'seen', outcome, '%s', 'test:runner', 'runner', \
                version || ':' || attempt || ':' || outcome || ':' || (SELECT COUNT(*) FROM schema_history), \
                CURRENT_TIMESTAMP FROM schema_history WHERE version = 2;
                """.formatted("0".repeat(64));
        Path dir = files(Map.of("V1__one.sql", ONE, "V2__seeing.sql", seeing));

        assertThat(migrator(dir).migrate()).containsExactly(1, 2);

        assertThat(JdbcClient.create(pool).sql("SELECT response FROM request_receipt WHERE author_id = 'test:runner' AND operation_key = 'seen'")
                .query(String.class).list()).as("seen by V2 itself: its own row FAILED, two rows in all").containsExactly("2:1:FAILED:2");
        assertThat(history()).isEqualTo(List.of(succeeded(1, 1, "V1__one.sql", ONE, T0),
                succeeded(2, 1, "V2__seeing.sql", seeing, T0)));
    }

    /**
     * RUN-012 (SCH-009): the same version by two runners at once. The first runner is held inside its file (its claim is taken and
     * not committed) by a lock the test holds; the second then claims the same (version, attempt) and waits for the first in the
     * database. Both waits are seen in the lock-wait view of the database ({@code pg_blocking_pids}, which names the holder's
     * backend), with a deadline that fails the test; nothing sleeps. When the lock is released the first commits, the second gets
     * the duplicate key, reads the history once, finds the version SUCCEEDED with its digest and skips it.
     */
    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0231")
    @Test
    void run012_twoRunnersOnTheSameVersionTheSecondWaitsInTheDatabaseAndSkips() throws Exception {
        JdbcClient jdbc = JdbcClient.create(pool);
        jdbc.sql(TWO).update();
        String gated = "SELECT COUNT(*) FROM common_code;\n" + ONE;
        Path dir = files(Map.of("V1__one.sql", gated));
        try (Connection holder = pool.getConnection()) {
            holder.setAutoCommit(false);
            try (Statement lock = holder.createStatement()) {
                lock.execute("LOCK TABLE common_code IN ACCESS EXCLUSIVE MODE");
            }
            int holderBackend = backendOf(holder);
            try {
                Future<List<Integer>> first = Parallel.start(() -> migrator(dir).migrate());
                int firstBackend = awaitBackendBlockedBy(jdbc, holderBackend);
                Future<List<Integer>> second = Parallel.start(() -> migrator(dir).migrate());
                awaitBackendBlockedBy(jdbc, firstBackend);

                holder.commit();

                assertThat(first.get(60, TimeUnit.SECONDS)).as("the first runner applied V1").containsExactly(1);
                assertThat(second.get(60, TimeUnit.SECONDS)).as("the second runner applied nothing").isEmpty();
            } finally {
                holder.rollback();
            }
        }
        assertThat(history()).as("exactly one row, SUCCEEDED").isEqualTo(List.of(succeeded(1, 1, "V1__one.sql", gated, T0)));
        assertThat(tableExists("code_revision")).isTrue();
    }

    /**
     * MCR-01: a second runner reaches a file with data checks (the shipped V59) while the first runner is inside that file. The
     * first is held by an {@code ACCESS SHARE} lock the test holds on {@code test_case}: the pre-check {@code EXCLUSIVE} lock on
     * both tables and the {@code ALTER TABLE test_case_alias} statements proceed (taking {@code AccessExclusiveLock} on
     * {@code test_case_alias}), and {@code ALTER TABLE test_case} waits for {@code AccessExclusiveLock} on {@code test_case}. The
     * second runner must wait for the claim of the attempt (a transaction lock), not for a table of the file while it holds
     * another one: when the first goes on, the two end without a deadlock, every version is applied once by one of them and the
     * history holds one SUCCEEDED row per version.
     */
    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0241")
    @DisplayName("MCR-01: a second runner that reaches a file with data checks while the first runner is inside it waits for the claim, then skips the file; no deadlock")
    @Test
    void mcr01_theDataChecksOfASecondRunnerWaitForTheClaimOfTheFirst() throws Exception {
        List<MigrationFile> shipped = shippedFiles();
        Map<String, String> throughV58 = new LinkedHashMap<>();
        Map<String, String> all = new LinkedHashMap<>();
        for (MigrationFile file : shipped) {
            if (file.version() <= 58) {
                throughV58.put(file.fileName(), file.text());
            }
            all.put(file.fileName(), file.text());
        }
        migrator(files(throughV58)).migrate();
        Path dir = files(all);
        List<Integer> pending = shipped.stream().map(MigrationFile::version).filter(v -> v > 58).toList();
        JdbcClient jdbc = JdbcClient.create(pool);
        String secondWaitsFor;
        List<Integer> first;
        List<Integer> second;
        try (Connection holder = pool.getConnection()) {
            holder.setAutoCommit(false);
            try (Statement lock = holder.createStatement()) {
                lock.execute("LOCK TABLE test_case IN ACCESS SHARE MODE");
            }
            int holderBackend = backendOf(holder);
            try {
                Future<List<Integer>> firstRun = Parallel.start(() -> migrator(dir).migrate());
                int firstBackend = awaitBackendBlockedBy(jdbc, holderBackend);
                assertThat(grantedModesOn(jdbc, firstBackend, "test_case_alias"))
                        .as("the first runner is inside V59: it holds test_case_alias exclusively")
                        .contains("AccessExclusiveLock");
                assertThat(grantedModesOn(jdbc, firstBackend, "test_case"))
                        .as("and has not altered test_case yet").doesNotContain("AccessExclusiveLock");
                Future<List<Integer>> secondRun = Parallel.start(() -> migrator(dir).migrate());
                int secondBackend = awaitBackendBlockedBy(jdbc, firstBackend);
                secondWaitsFor = awaitedLockOf(jdbc, secondBackend);

                holder.commit();

                first = firstRun.get(60, TimeUnit.SECONDS);
                second = secondRun.get(60, TimeUnit.SECONDS);
            } finally {
                holder.rollback();
            }
        }
        assertThat(secondWaitsFor).as("the second runner waits for the claim of the first, not for a table of the file")
                .isEqualTo("transactionid");
        assertThat(first).as("the first runner applied V59").startsWith(59);
        assertThat(Stream.concat(first.stream(), second.stream()).sorted().toList())
                .as("each pending version is applied once, by one of the two").isEqualTo(pending);
        assertThat(history()).as("one row per version: attempt 1, SUCCEEDED")
                .allMatch(r -> r.attempt() == 1 && r.outcome() == Outcome.SUCCEEDED);
        assertThat(history().stream().map(Row::version)).containsExactlyElementsOf(
                shipped.stream().map(MigrationFile::version).toList());
        assertThat(tableExists("test_case_alias")).isTrue();
        assertThat(tableExists("test_case")).isTrue();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9559")
    @DisplayName("two runners that upgrade 17.0.2 at once both end: one drops the check of the history table, the other finds it gone")
    @Test
    void twoRunnersFromTheLastFileOf1702DropTheCheckOfTheHistoryOnce() {
        List<MigrationFile> shipped = shippedFiles();
        Map<String, String> throughV56 = new LinkedHashMap<>();
        Map<String, String> all = new LinkedHashMap<>();
        for (MigrationFile file : shipped) {
            if (file.version() <= 56) {
                throughV56.put(file.fileName(), file.text());
            }
            all.put(file.fileName(), file.text());
        }
        migrator(files(throughV56)).migrate();
        JdbcClient jdbc = JdbcClient.create(pool);
        // as 17.0.2 created the table
        jdbc.sql("ALTER TABLE schema_history ADD CONSTRAINT ck_schema_history_outcome CHECK (outcome IN ('SUCCEEDED', 'FAILED'))")
                .update();
        Path dir = files(all);
        Callable<List<Integer>> runner = runnersThatDropTheCheckTogether(dir);
        List<Integer> applied = Parallel.all(List.of(runner, runner)).stream().flatMap(List::stream).sorted().toList();
        assertThat(applied).as("each version after 56 is applied once, by one of the two")
                .containsExactlyElementsOf(shipped.stream().map(MigrationFile::version).filter(v -> v > 56).toList());
        assertThat(history()).allMatch(r -> r.attempt() == 1 && r.outcome() == Outcome.SUCCEEDED);
        assertThat(jdbc.sql("SELECT COUNT(*) FROM pg_constraint WHERE contype = 'c' AND conrelid = 'schema_history'::regclass")
                .query(Long.class).single()).isZero();
    }

    /** What each of two runners calls: a migration that has seen the check waits until the other has too, then both drop it. */
    private Callable<List<Integer>> runnersThatDropTheCheckTogether(Path dir) {
        CyclicBarrier bothSawTheCheck = new CyclicBarrier(2);
        SchemaHistoryRepository history = new SchemaHistoryRepository(JdbcClient.create(pool), pool) {
            @Override
            public void dropOutcomeCheck() {
                try {
                    bothSawTheCheck.await(60, TimeUnit.SECONDS);
                } catch (InterruptedException | BrokenBarrierException | TimeoutException e) {
                    throw new IllegalStateException("the other runner did not come to drop the check", e);
                }
                super.dropOutcomeCheck();
            }
        };
        return () -> TestSchemaServices.migrator(pool, props(dir, schema), clock, new SqlBuilder(pool), history).migrate();
    }

    /** The lock modes that {@code backend} holds on the table {@code table} (of any schema; the backend works in one). */
    private static List<String> grantedModesOn(JdbcClient jdbc, int backend, String table) {
        return jdbc.sql("SELECT l.mode FROM pg_locks l JOIN pg_class c ON c.oid = l.relation "
                + "WHERE l.pid = :pid AND l.granted AND c.relname = :table").param("pid", backend).param("table", table)
                .query((rs, _) -> rs.getString(1)).list();
    }

    /** The kind of the lock that {@code backend} waits for, with the table when it is one ({@code relation:<name>}). */
    private static String awaitedLockOf(JdbcClient jdbc, int backend) {
        return jdbc.sql("SELECT l.locktype || COALESCE(':' || c.relname, '') FROM pg_locks l "
                + "LEFT JOIN pg_class c ON c.oid = l.relation WHERE l.pid = :pid AND NOT l.granted")
                .param("pid", backend).query(String.class).single();
    }

    private static int backendOf(Connection connection) throws SQLException {
        try (Statement statement = connection.createStatement(); ResultSet rs = statement.executeQuery("SELECT pg_backend_pid()")) {
            rs.next();
            return rs.getInt(1);
        }
    }

    /** The backends that wait for a lock that the backend {@code holder} holds (the lock-wait view of PostgreSQL). */
    private static List<Integer> backendsBlockedBy(JdbcClient jdbc, int holder) {
        return jdbc.sql("SELECT pid FROM pg_stat_activity WHERE wait_event_type = 'Lock' AND :holder = ANY (pg_blocking_pids(pid))")
                .param("holder", holder).query((rs, _) -> rs.getInt(1)).list();
    }

    /** Returns the backend that waits for {@code holder}; fails when none does by the deadline. */
    private static int awaitBackendBlockedBy(JdbcClient jdbc, int holder) {
        await().atMost(Duration.ofSeconds(30)).pollInterval(Duration.ofMillis(10))
                .until(() -> !backendsBlockedBy(jdbc, holder).isEmpty());
        return backendsBlockedBy(jdbc, holder).getFirst();
    }

    /**
     * RUN-013 (SCH-003, SCH-021): a changed applied file stops the run before anything is applied, and adds no row to the history (the
     * change of a file is not an attempt). The history stays as it was, so the original files are still intact.
     */
    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0228")
    @DisplayName("SCH-003 / SCH-021: a changed file stops before anything is applied and adds no row")
    @Test
    void sch003_021_run013_aChangedFileStopsBeforeAnythingIsAppliedAndAddsNoRow() {
        Path original = files(Map.of("V1__one.sql", ONE, "V2__two.sql", TWO, "V3__three.sql", THREE));
        String editedTwo = TWO + "-- edited\n";
        Path edited = files(Map.of("V1__one.sql", ONE, "V2__two.sql", editedTwo, "V3__three.sql", THREE, "V4__four.sql", FOUR));
        migrator(original).migrate();
        List<Row> before = history();

        InfrastructureException mismatch = refusedWith(() -> migrator(edited).migrate(),
                InfrastructureCode.SCHEMA_DIGEST_MISMATCH);

        assertThat(mismatch.args()).containsExactly("2", "V2__two.sql", digest(TWO).hex(), digest(editedTwo).hex());
        assertThat(history()).as("no row is added").isEqualTo(before);
        assertThat(tableExists("t_four")).as("the pending V4 was not applied").isFalse();
        assertRefusedWith(() -> verifier(edited).verify(), InfrastructureCode.SCHEMA_DIGEST_MISMATCH);
        verifier(original).verify();
        // and again: still refused, still no row
        assertRefusedWith(() -> migrator(edited).migrate(), InfrastructureCode.SCHEMA_DIGEST_MISMATCH);
        assertThat(history()).isEqualTo(before);
        assertThat(tableExists("common_code")).isTrue();
    }

    /**
     * RUN-015 (SCH-004, SCH-005, SCH-020): a failed file leaves a FAILED row of its attempt; the next run uses the next attempt for
     * the same version and keeps the earlier rows: attempt 1 and 2 stay FAILED, attempt 3 is SUCCEEDED.
     */
    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0213")
    @DisplayName("SCH-004 / SCH-005 / SCH-020: a failed file is retried with the next attempt and every attempt is kept")
    @Test
    void sch004_005_020_run015_aFailedFileIsRetriedWithTheNextAttemptAndEveryAttemptIsKept() {
        Path broken = files(Map.of("V1__one.sql", ONE, "V2__two.sql", TWO, "V3__three.sql", BROKEN_THREE,
                "V4__four.sql", FOUR));
        InfrastructureException failure = refusedWith(() -> migrator(broken).migrate(),
                InfrastructureCode.SCHEMA_MIGRATION_FAILED);
        assertThat(failure.args()).containsExactly("3", "V3__three.sql");
        assertThat(failure.getCause()).as("the database failure is the cause").isNotNull();
        assertThat(history()).isEqualTo(List.of(succeeded(1, 1, "V1__one.sql", ONE, T0),
                succeeded(2, 1, "V2__two.sql", TWO, T0), failedThree(1)));
        assertThat(tableExists("t_four")).as("V4 waits for V3").isFalse();
        // PostgreSQL has transactional DDL: the whole file is rolled back, the statement that ran before the failure is gone
        assertThat(tableExists("t_half")).as("no partial V3 objects (transactional DDL)").isFalse();
        assertRefusedWith(() -> verifier(broken).verify(), InfrastructureCode.SCHEMA_RECORDED_FAILED);
        // a second try without a fix is attempt 2: a new row, the first one is kept
        assertRefusedWith(() -> migrator(broken).migrate(), InfrastructureCode.SCHEMA_MIGRATION_FAILED);
        assertThat(history().stream().filter(r -> r.version() == 3).toList()).isEqualTo(List.of(
                failedThree(1), failedThree(2)));
        // after the fix V3 and V4 apply: attempt 3
        Path fixed = files(Map.of("V1__one.sql", ONE, "V2__two.sql", TWO, "V3__three.sql", THREE, "V4__four.sql",
                FOUR));
        clock.set(T0.plusSeconds(60));
        assertThat(migrator(fixed).migrate()).containsExactly(3, 4);
        assertThat(history().stream().filter(r -> r.version() == 3).toList()).isEqualTo(List.of(
                failedThree(1), failedThree(2),
                succeeded(3, 3, "V3__three.sql", THREE, T0.plusSeconds(60))));
        assertThat(history().stream().filter(r -> r.version() == 4).toList())
                .containsExactly(succeeded(4, 1, "V4__four.sql", FOUR, T0.plusSeconds(60)));
        verifier(fixed).verify();
        assertThat(tableExists("t_four")).isTrue();
    }

    /** A data source that refuses every connection once a connection of it was rolled back (the database is gone after the failure). */
    @NullMarked
    private static DataSource refusingAfterRollback(DataSource target) {
        AtomicBoolean rolledBack = new AtomicBoolean();
        return new DelegatingDataSource(target) {
            @Override
            public Connection getConnection() throws SQLException {
                if (rolledBack.get()) {
                    throw new SQLException("the database is not reachable any more (the test took it away)");
                }
                Connection real = super.getConnection();
                return (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(), new Class<?>[] {Connection.class},
                        (_, method, args) -> {
                            if ("rollback".equals(method.getName())) {
                                rolledBack.set(true);
                            }
                            try {
                                return method.invoke(real, args);
                            } catch (InvocationTargetException e) {
                                throw e.getCause();
                            }
                        });
            }
        };
    }

    /** SCH-034: a failure while the failure is recorded does not hide the failure of the file. */
    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0236")
    @DisplayName("SCH-034: the cause survives a failure to record the failure")
    @Test
    void sch034_theCauseSurvivesAFailureToRecordTheFailure() {
        // the statement of the file fails, the attempt is rolled back, and from then on the database cannot be reached, so the FAILED
        // row cannot be written: the failure of the file is what the caller learns, the failure of recording it is attached to it
        String failing = "INSERT INTO no_such_table (id) VALUES (1);\n";
        migrator(files(Map.of("V1__one.sql", ONE))).migrate();
        Path dir = files(Map.of("V1__one.sql", ONE, "V2__two.sql", failing));

        InfrastructureException failure = refusedWith(
                () -> TestSchemaServices.migrator(refusingAfterRollback(pool), props(dir, schema), clock).migrate(),
                InfrastructureCode.SCHEMA_MIGRATION_FAILED);

        assertThat(failure.args()).containsExactly("2", "V2__two.sql");
        assertThat(failure.getCause()).as("the original failure of the file").isInstanceOf(DataAccessException.class)
                .hasMessageContaining("no_such_table");
        assertThat(failure.getSuppressed()).as("the failure of recording it").hasSize(1);
        assertThat(failure.getSuppressed()[0]).isInstanceOf(DataAccessException.class);
        assertThat(history().stream().filter(r -> r.version() == 2)).as("no row of the failed attempt was written").isEmpty();
    }

    /** RUN-014 (SCH-006): a gap in the files is refused before the database is touched. */
    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0238")
    @DisplayName("SCH-006 / RUN-014: a gap in the files is refused")
    @Test
    void sch006_run014_aGapInTheFilesIsRefused() {
        Path gap = files(Map.of("V1__one.sql", ONE, "V3__three.sql", THREE));
        assertThat(refusedWith(() -> migrator(gap).migrate(), InfrastructureCode.SCHEMA_VERSION_GAP).args())
                .containsExactly("2", "3");
        assertThat(tableExists("schema_history")).as("nothing was created").isFalse();
        assertThat(tableExists("code_revision")).isFalse();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0224")
    @DisplayName("SCH-006 / RUN-014: a late file below an applied version is refused")
    @Test
    void sch006_run014_aLateFileBelowAnAppliedVersionIsRefused() {
        Path all = files(Map.of("V1__one.sql", ONE, "V2__two.sql", TWO, "V3__three.sql", THREE));
        migrator(files(Map.of("V1__one.sql", ONE))).migrate();
        TestSchemaServices.history(pool).append(succeeded(3, 1, "V3__three.sql", THREE, T0));
        List<Row> before = history();
        assertThat(refusedWith(() -> migrator(all).migrate(), InfrastructureCode.SCHEMA_OUT_OF_ORDER).args())
                .containsExactly("2", "V2__two.sql", "3");
        assertThat(history()).isEqualTo(before);
        assertThat(tableExists("common_code")).isFalse();
    }

    /**
     * RUN-029: the encoding of the test database is proved by the probe query of {@code SqlBuilder}: the text of three code points
     * comes back whole, which the judgment accepts. The real database and the real {@code SqlBuilder} (the product name from the
     * connection) answer; nothing is replaced.
     */
    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0239")
    @DisplayName("RUN-029: the test database answers the encoding probe with the text whole")
    @Test
    void run029_theTestDatabaseAnswersTheEncodingProbeWithTheTextWhole() {
        SqlBuilder dialect = new SqlBuilder(pool);
        DatabaseEncodingRepository encodings = TestSchemaServices.encodings(pool, dialect);

        EncodingProbe probe = encodings.encodingProbe();

        assertThat(probe.value()).as("the probe text, whole").isEqualTo("한글😀").isEqualTo(SqlBuilder.ENCODING_PROBE_TEXT);
        assertThat(probe.length()).as("code points").isEqualTo(3);
        DatabaseEncoding.requireUtf8(probe.length(), probe.value());
    }

    /**
     * A schema name of this test alone, reserved in the test database: a name that a failed or interrupted earlier run (or a mutant of
     * the migrator) left behind as a schema can never make the check below fail, and what a run makes under it is dropped.
     */
    private static String unusedSchemaName() {
        return TestDatabase.shared().reserveSchemaName();
    }

    /**
     * RUN-033: {@code migrate} on the test PostgreSQL with the real migrator and the real repository, and a {@link SqlBuilder} of the test
     * that changes the text of one probe query only (nothing of the product is replaced); the encoding is refused before any DDL: the
     * schema that the properties name is not made and neither is the history table nor a table of the file.
     */
    private InfrastructureException encodingRefusedBeforeAnyDdl(SqlBuilder dialect, String named) {
        Path dir = files(Map.of("V1__one.sql", ONE));
        SchemaMigrator refusing = TestSchemaServices.migrator(pool, props(dir, named), clock, dialect);

        InfrastructureException refused = refusedWith(refusing::migrate, InfrastructureCode.SCHEMA_ENCODING_NOT_UTF8);

        SchemaHistoryRepository repository = TestSchemaServices.history(pool);
        assertThat(repository.schemaExists(named)).as("the named schema is not created").isFalse();
        assertThat(repository.tableExists()).as("the history table is not created").isFalse();
        assertThat(tableExists("code_revision")).as("no file is applied").isFalse();
        return refused;
    }

    /** RUN-033 (a): a database that answers with the right length and a text that lost the Korean letters. */
    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0237")
    @DisplayName("RUN-033: a lossy answer is refused before any ddl")
    @Test
    void run033_aLossyAnswerIsRefusedBeforeAnyDdl() {
        SqlBuilder lossy = new SqlBuilder(pool) {
            @Override
            public String generateEncodingProbe() {
                return "SELECT CHAR_LENGTH(CAST(? AS VARCHAR(40))), REPLACE(CAST(? AS VARCHAR(40)), '한글', '??')";
            }
        };

        InfrastructureException refused = encodingRefusedBeforeAnyDdl(lossy, unusedSchemaName());

        assertThat(refused.args()).containsExactly("length=3, value=??😀");
    }

    /** RUN-033 (b): a probe that fails on the real database with a data exception (22P05: the text has no equivalent in LATIN1). */
    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0233")
    @DisplayName("RUN-033: a data exception of the probe is refused before any ddl")
    @Test
    void run033_aDataExceptionOfTheProbeIsRefusedBeforeAnyDdl() {
        SqlBuilder failing = new SqlBuilder(pool) {
            @Override
            public String generateEncodingProbe() {
                return "SELECT LENGTH(CONVERT_TO(CAST(? AS VARCHAR(40)), 'LATIN1')), CAST(? AS VARCHAR(40))";
            }
        };

        InfrastructureException refused = encodingRefusedBeforeAnyDdl(failing, unusedSchemaName());

        assertThat(refused.args()).containsExactly("SQLSTATE=22P05");
        assertThat(refused.getCause()).as("the failure of the database is the cause").isInstanceOf(DataAccessException.class);
    }

    /**
     * RUN-002: {@code migrate} with a builder whose connection reports another product than PostgreSQL (the test PostgreSQL runs
     * the statements, the builder reads the name): refused (DATABASE_PRODUCT_UNSUPPORTED) before the named schema, the history table
     * or a table of a file is made.
     */
    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9560")
    @DisplayName("RUN-002: another product than PostgreSQL is refused before any ddl")
    @Test
    void run002_anotherProductIsRefusedBeforeAnyDdl() throws java.sql.SQLException {
        String named = unusedSchemaName();
        Path dir = files(Map.of("V1__one.sql", ONE));
        SqlBuilder mysql = new SqlBuilder(org.veridger.database.support.ReportingDataSource.of("MySQL").source());
        SchemaMigrator refusing = TestSchemaServices.migrator(pool, props(dir, named), clock, mysql);

        assertRefusedWith(refusing::migrate, InfrastructureCode.DATABASE_PRODUCT_UNSUPPORTED);

        SchemaHistoryRepository repository = TestSchemaServices.history(pool);
        assertThat(repository.schemaExists(named)).as("the named schema is not created").isFalse();
        assertThat(repository.tableExists()).as("the history table is not created").isFalse();
        assertThat(tableExists("code_revision")).as("no file is applied").isFalse();
    }

    /** RUN-029: {@code migrate} runs the probe before anything is changed and applies the files on the test database. */
    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9481")
    @DisplayName("RUN-029: migrate proves the encoding and applies")
    @Test
    void run029_migrateProvesTheEncodingAndApplies() {
        Path dir = files(Map.of("V1__one.sql", ONE));

        assertThat(migrator(dir).migrate()).containsExactly(1);
        assertThat(tableExists("code_revision")).isTrue();
    }


    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0227")
    @DisplayName("SCH-007: names that do not match are rejected not skipped")
    @ParameterizedTest
    @ValueSource(strings = {"v1__x.sql", "V1_x.sql", "V01__x.sql", "V1__x.txt", "V1__X.sql"})
    void sch007_namesThatDoNotMatchAreRejectedNotSkipped(String name) {
        Path dir = files(Map.of(name, ONE));
        assertThat(refusedWith(() -> migrator(dir).migrate(), InfrastructureCode.SCHEMA_FILE_NAME_INVALID).args())
                .containsExactly(name);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0223")
    @DisplayName("SCH-008: comments blank lines and semicolons in literals are split correctly")
    @Test
    void sch008_commentsBlankLinesAndSemicolonsInLiteralsAreSplitCorrectly() {
        String text = """
                -- a comment with a semicolon; inside

                CREATE TABLE common_code (code_group VARCHAR(20) NOT NULL, code VARCHAR(32) NOT NULL, \
                name_ko VARCHAR(200) NOT NULL, name_en VARCHAR(200) NOT NULL, sort_order INTEGER NOT NULL, \
                state VARCHAR(10) NOT NULL, direction VARCHAR(10) DEFAULT 'CANONICAL' NOT NULL, \
                version BIGINT DEFAULT 0 NOT NULL, created_by VARCHAR(200) NOT NULL, \
                CONSTRAINT pk_common_code PRIMARY KEY (code_group, code));

                /* block; comment */
                INSERT INTO common_code (code_group, code, name_ko, name_en, sort_order, state, direction, version, created_by) \
                VALUES ('ISSUE_CATEGORY', 'one', '하나', 'one; two', 1, 'ACTIVE', 'CANONICAL', 0, 'user:owner');
                INSERT INTO common_code (code_group, code, name_ko, name_en, sort_order, state, direction, version, created_by) \
                VALUES ('ISSUE_CATEGORY', 'two', '둘', 'it''s', 2, 'ACTIVE', 'CANONICAL', 0, 'user:owner');
                """;
        migrator(files(Map.of("V1__text.sql", text))).migrate();
        assertThat(JdbcClient.create(pool).sql("SELECT name_en FROM common_code ORDER BY sort_order").query(String.class).list())
                .containsExactly("one; two", "it's");
    }

    /** Two runners over all the files of the product at the same time (no control of the overlap: RUN-012 makes it certain). */
    private List<List<Integer>> twoMigrationsAtOnce() {
        SchemaProperties real = new SchemaProperties(SchemaProperties.DEFAULT_LOCATION, true, schema);
        Callable<List<Integer>> migrate = () -> TestSchemaServices.migrator(pool, real, clock).migrate();
        return Parallel.all(List.of(migrate, migrate));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9482")
    @DisplayName("SCH-009: two migrations at once leave the schema whole with one success per version")
    @Test
    void sch009_twoMigrationsAtOnceLeaveTheSchemaWholeWithOneSuccessPerVersion() {
        List<List<Integer>> applied = twoMigrationsAtOnce();
        // the loser of a version gets the duplicate key, finds it SUCCEEDED and goes on: it is never refused, and each version is
        // applied by exactly one of the two
        assertThat(applied.stream().flatMap(List::stream).sorted().toList())
                .containsExactlyElementsOf(shippedFiles().stream().map(MigrationFile::version).toList());
        assertThat(history()).as("one row per version: attempt 1, SUCCEEDED")
                .allMatch(r -> r.attempt() == 1 && r.outcome() == Outcome.SUCCEEDED);
        assertThat(history().stream().map(Row::version))
                .containsExactlyElementsOf(shippedFiles().stream().map(MigrationFile::version).toList());
        assertThat(tableExists("request_receipt")).isTrue();
        assertThat(tableExists("issue")).isTrue();
        assertThat(tableExists("spec")).isTrue();
        assertThat(JdbcClient.create(pool).sql("SELECT COUNT(*) FROM common_code").query(Integer.class).single())
                .isEqualTo(43);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0221")
    @Test
    void sch010_anApplicationStartsOnlyOnAnUpToDateSchema() {
        Path two = files(Map.of("V1__one.sql", ONE, "V2__two.sql", TWO));
        migrator(two).migrate();
        Path three = files(Map.of("V1__one.sql", ONE, "V2__two.sql", TWO, "V3__three.sql", THREE));
        assertThat(refusedWith(() -> verifier(three).verify(), InfrastructureCode.SCHEMA_PENDING).args())
                .containsExactly("3", "V3__three.sql");
        verifier(two).verify();
        Path one = files(Map.of("V1__one.sql", ONE));
        assertThat(refusedWith(() -> verifier(one).verify(), InfrastructureCode.SCHEMA_APPLIED_FILE_MISSING).args())
                .containsExactly("2", "V2__two.sql");
    }

    /**
     * A database in some state, the files the starting application carries, and what the refusal must name. Bringing the
     * database into its state fails with {@code applyFailure} when that is not null (a file that fails is that state).
     */
    private record Refusal(String name, Map<String, String> applied, @Nullable InfrastructureCode applyFailure,
            Map<String, String> running, String message) {
        @Override
        public String toString() {
            return name;
        }
    }

    static Stream<Refusal> refusals() {
        Map<String, String> two = Map.of("V1__one.sql", ONE, "V2__two.sql", TWO);
        return Stream.of(
                new Refusal("a version is pending", two, null, Map.of("V1__one.sql", ONE, "V2__two.sql", TWO,
                        "V3__three.sql", THREE), "SCHEMA_PENDING [3, V3__three.sql]"),
                new Refusal("a version failed", Map.of("V1__one.sql", ONE, "V2__two.sql", TWO, "V3__three.sql",
                        BROKEN_THREE), InfrastructureCode.SCHEMA_MIGRATION_FAILED,
                        Map.of("V1__one.sql", ONE, "V2__two.sql", TWO, "V3__three.sql", BROKEN_THREE),
                        "SCHEMA_RECORDED_FAILED [3, V3__three.sql]"),
                new Refusal("an applied file was edited", two, null, Map.of("V1__one.sql", ONE, "V2__two.sql",
                        TWO + "-- edited\n"), "SCHEMA_DIGEST_MISMATCH [2, V2__two.sql,"),
                new Refusal("an applied version has no file", two, null, Map.of("V1__one.sql", ONE),
                        "SCHEMA_APPLIED_FILE_MISSING [2, V2__two.sql]"));
    }

    private ConfigurableApplicationContext startApplication(Path dir) {
        return SchemaFiles.startGuard(pool, clock, dir);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-1115")
    @DisplayName("SCH-003 / SCH-021: the application refuses to start on a schema that is not up to date")
    @ParameterizedTest
    @MethodSource("refusals")
    void sch003_010_theApplicationRefusesToStartOnASchemaThatIsNotUpToDate(Refusal refusal) {
        Path applied = files(refusal.applied());
        if (refusal.applyFailure() == null) {
            migrator(applied).migrate();
        } else {
            assertRefusedWith(() -> migrator(applied).migrate(), refusal.applyFailure());
        }
        Path running = files(refusal.running());
        assertThatThrownBy(() -> startApplication(running)).isInstanceOf(BeanCreationException.class)
                .hasStackTraceContaining(refusal.message());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0217")
    @Test
    void sch010_theApplicationStartsOnAnUpToDateSchema() {
        Path two = files(Map.of("V1__one.sql", ONE, "V2__two.sql", TWO));
        migrator(two).migrate();
        try (var context = startApplication(two)) {
            assertThat(context.isActive()).isTrue();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0219")
    @Test
    void sch010_aDatabaseThatWasNeverMigratedIsRefused() {
        Path two = files(Map.of("V1__one.sql", ONE, "V2__two.sql", TWO));
        TestSchema empty = databases.newSchema();
        assertRefusedWith(() -> TestSchemaServices.verifier(empty.dataSource(), props(two, empty.name()))
                .verify(), InfrastructureCode.SCHEMA_HISTORY_MISSING);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0232")
    @DisplayName("SCH-011: line endings do not change the digest")
    @Test
    void sch011_lineEndingsDoNotChangeTheDigest() {
        Path lf = files(Map.of("V1__one.sql", ONE));
        Path crlf = files(Map.of("V1__one.sql", ONE.replace("\n", "\r\n")));
        migrator(lf).migrate();
        assertThat(migrator(crlf).migrate()).isEmpty();
        verifier(crlf).verify();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0225")
    @DisplayName("SCH-015: a neighbor schema is left untouched")
    @Test
    void sch015_aNeighbourSchemaIsLeftUntouched() {
        // the neighbor schema is another program's schema with a table of its own; the schema of the product is the one the
        // migrator creates
        DataSource database = databases.database().pool();
        String neighbour = databases.newSchema().name();
        String named = databases.reserveSchemaName();
        JdbcClient jdbc = JdbcClient.create(database);
        jdbc.sql("CREATE TABLE " + neighbour + ".defect (id VARCHAR(20) NOT NULL, title VARCHAR(50), "
                + "CONSTRAINT pk_neighbour_defect PRIMARY KEY (id))").update();
        jdbc.sql("INSERT INTO " + neighbour + ".defect (id, title) VALUES ('OLD-D-1', 'old')").update();
        SchemaProperties properties = new SchemaProperties(SchemaProperties.DEFAULT_LOCATION, true, named);
        // the data source of the product names its schema itself: here the schema that the migrator creates
        DataSource product = TestDatabase.scoped(database, named);
        TestSchemaServices.migrator(product, properties, clock).migrate();
        TestSchemaServices.verifier(product, properties).verify();
        assertThat(jdbc.sql("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = :schema")
                .param("schema", neighbour).query(Integer.class).single()).isEqualTo(1);
        assertThat(jdbc.sql("SELECT title FROM " + neighbour + ".defect WHERE id = 'OLD-D-1'").query(String.class).single())
                .isEqualTo("old");
        assertThat(jdbc.sql("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = :schema")
                .param("schema", named).query(Integer.class).single()).isEqualTo(SchemaCatalogTest.TABLES.size());
    }

    /** The migration files that the product ships (V1 to Vn of {@code classpath:db/}), as the migrator reads them. */
    private static List<MigrationFile> shippedFiles() {
        return MigrationFile.load(new PathMatchingResourcePatternResolver(SchemaMigratorTest.class.getClassLoader()),
                SchemaProperties.DEFAULT_LOCATION);
    }

}
