// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import javax.sql.DataSource;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.database.repository.SchemaHistoryRepository.Outcome;
import org.veridger.database.repository.SchemaHistoryRepository.Row;
import org.veridger.database.repository.SchemaPlacementRepository;
import org.veridger.database.schema.GrantTemplate;
import org.veridger.database.schema.MigrationFile;
import org.veridger.database.schema.SchemaMigrator;
import org.veridger.database.schema.SchemaProperties;
import org.veridger.database.support.Parallel;
import org.veridger.database.time.UtcTime;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;
import org.veridger.domain.value.Sha256;
import org.veridger.testing.database.LockWaits;
import org.veridger.testing.database.TestSchemaServices;
import org.veridger.testplatform.database.ClonedDatabase;
import org.veridger.testplatform.database.SchemaDataSource;
import org.veridger.testplatform.database.TestDatabases;
import org.veridger.testplatform.database.TestSql;

/** Integration tests for schema placement, ownership checks, moves from {@code public}, rollback and concurrency. */
@VeridgerKind("INT")
class SchemaPlacementTest {

    private static final int RELEASE_17_0_2_VERSION = 56;
    private static final Instant T0 = Instant.parse("2026-12-21T00:00:00Z");
    private static final Pattern GRANT_TABLE = Pattern.compile(
            "GRANT\\s+(?:SELECT|INSERT|UPDATE|DELETE|MAINTAIN)(?:,\\s*(?:SELECT|INSERT|UPDATE|DELETE|MAINTAIN))*"
                    + "\\s+ON\\s+([a-z][a-z0-9_]{0,29})\\s+TO\\s+\\$\\{dml_account}");

    private static SchemaProperties properties(String schema) {
        return new SchemaProperties(SchemaProperties.DEFAULT_LOCATION, true, schema);
    }

    private static SchemaMigrator migrator(DataSource dataSource, String schema) {
        return TestSchemaServices.migrator(SchemaDataSource.of(dataSource, schema), properties(schema),
                Clock.fixed(T0, java.time.ZoneOffset.UTC));
    }

    private static List<String> tablesIn(JdbcClient jdbc, String schema) {
        return jdbc.sql("SELECT tablename FROM pg_tables WHERE schemaname = :schema ORDER BY tablename")
                .param("schema", schema).query((rs, _) -> rs.getString(1)).list();
    }

    private static boolean ledgerSchemaExists(JdbcClient jdbc) {
        return jdbc.sql("SELECT COUNT(*) FROM pg_namespace WHERE nspname = 'ledger'")
                .query(Long.class).single() > 0;
    }

    private static List<String> databaseDefaultSearchPath(JdbcClient jdbc) {
        return jdbc.sql("""
                SELECT setting FROM pg_db_role_setting s
                JOIN pg_database d ON d.oid = s.setdatabase
                CROSS JOIN LATERAL unnest(s.setconfig) AS setting
                WHERE d.datname = current_database() AND s.setrole = 0 AND setting LIKE 'search_path=%'
                """).query((rs, _) -> rs.getString(1)).list();
    }

    private static Set<String> tablePrivilegesIn(JdbcClient jdbc, String schema, String account) {
        return new TreeSet<>(jdbc.sql("""
                SELECT table_name || ':' || privilege_type
                FROM information_schema.table_privileges
                WHERE table_schema = :schema AND grantee = lower(:account)
                ORDER BY table_name, privilege_type
                """).param("schema", schema).param("account", account).query((rs, _) -> rs.getString(1)).list());
    }

    /**
     * A database that the shipped files up to {@code last} made in the schema {@code public}, as the releases before 18.0 did by
     * default: a copy of the template of that version with its tables moved there.
     */
    private static ClonedDatabase installationInPublic(int last) {
        ClonedDatabase db = TestDatabases.shared().newDatabaseAt(last);
        try {
            TestSql.client(db.owner()).sql("""
                    DO $$
                    DECLARE
                      tab RECORD;
                    BEGIN
                      FOR tab IN SELECT tablename FROM pg_tables WHERE schemaname = 'ledger'
                      LOOP
                        EXECUTE format('ALTER TABLE ledger.%I SET SCHEMA public', tab.tablename);
                      END LOOP;
                      DROP SCHEMA ledger;
                      EXECUTE format('ALTER DATABASE %I RESET search_path', current_database());
                    END
                    $$
                    """).update();
            return db;
        } catch (RuntimeException failure) {
            db.close();
            throw failure;
        }
    }

    private static void grantExistingPublicTables(JdbcClient ownerJdbc, String account) {
        Set<String> present = new TreeSet<>(tablesIn(ownerJdbc, "public"));
        String text;
        try {
            text = new ClassPathResource(GrantTemplate.LOCATION, GrantTemplate.class.getClassLoader())
                    .getContentAsString(StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("failed to read grant template", e);
        }
        for (String statement : text.split(";")) {
            String stripped = statement.lines().filter(line -> !line.strip().startsWith("--"))
                    .reduce("", (a, b) -> a.isEmpty() ? b : a + "\n" + b).strip();
            if (stripped.isEmpty()) {
                continue;
            }
            Matcher matcher = GRANT_TABLE.matcher(stripped);
            if (matcher.matches() && present.contains(matcher.group(1))) {
                ownerJdbc.sql(stripped.replace("${dml_account}", account)).update();
            }
        }
    }

    private static JdbcClient publicJdbc(ClonedDatabase db) {
        return TestSql.client(SchemaDataSource.of(db.owner(), "public"));
    }

    private static void seedLegacyProject(JdbcClient publicJdbc) {
        publicJdbc.sql("INSERT INTO project (id, code, title, version, created_by) "
                + "VALUES ('legacy-p1', 'LEGP', 'Legacy project', 1, 'user:owner')").update();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9562")
    @Test
    @DisplayName("an account that is a member of the role that owns the database without inheriting its rights is refused before anything is changed: the database would refuse it the change of its default schema")
    void aMemberThatDoesNotInheritTheRightsOfTheOwnerIsRefused() {
        try (ClonedDatabase db = TestDatabases.shared().newEmptyDatabase()) {
            JdbcClient ownerJdbc = TestSql.client(db.owner());
            assertThat(TestSql.client(db.app()).sql("SELECT pg_has_role(datdba, 'MEMBER') AND NOT pg_has_role(datdba, 'USAGE') "
                    + "FROM pg_database WHERE datname = current_database()").query(Boolean.class).single())
                    .as("the application account of the test database is a member of the owner account WITH INHERIT FALSE "
                            + "(the set-up of the test database grants it)").isTrue();

            assertThatThrownBy(() -> migrator(db.app(), SchemaProperties.DEFAULT_NAME).migrate())
                    .isInstanceOfSatisfying(InfrastructureException.class,
                            e -> assertThat(e.code()).isEqualTo(InfrastructureCode.SCHEMA_DATABASE_NOT_OWNED));

            assertThat(ledgerSchemaExists(ownerJdbc)).isFalse();
            assertThat(tablesIn(ownerJdbc, "public")).isEmpty();
            assertThat(databaseDefaultSearchPath(ownerJdbc)).isEmpty();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9563")
    @Test
    @DisplayName("a database in public that is not on the upgrade path is refused and keeps its tables in public, its rows and its default schema, so the earlier release that the refusal names still finds it")
    void aRefusedDatabaseInPublicIsNotMoved() {
        try (ClonedDatabase db = installationInPublic(RELEASE_17_0_2_VERSION - 1)) {
            JdbcClient publicJdbc = publicJdbc(db);
            seedLegacyProject(publicJdbc);
            JdbcClient ownerJdbc = TestSql.client(db.owner());
            List<String> tablesBefore = tablesIn(ownerJdbc, "public");

            assertThatThrownBy(() -> migrator(db.owner(), SchemaProperties.DEFAULT_NAME).migrate())
                    .isInstanceOfSatisfying(InfrastructureException.class, e -> {
                        assertThat(e.code()).isEqualTo(InfrastructureCode.SCHEMA_UPGRADE_PATH);
                        assertThat(e.args()).containsExactly("55", "17.0.2", "56");
                    });

            assertThat(tablesIn(ownerJdbc, "public")).isEqualTo(tablesBefore).contains("project", "schema_history");
            assertThat(ledgerSchemaExists(ownerJdbc)).isFalse();
            assertThat(databaseDefaultSearchPath(ownerJdbc)).isEmpty();
            assertThat(publicJdbc.sql("SELECT title FROM project").query(String.class).list()).containsExactly("Legacy project");
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9564")
    @Test
    @DisplayName("a database of 17.0.2 in public whose test cases do not all have their number is refused before anything is changed: its tables stay in public with their constraints and rows, and no schema and no default schema are made")
    void aDatabaseInPublicWithAnUnfinishedNumberingIsNotMoved() {
        try (ClonedDatabase db = installationInPublic(RELEASE_17_0_2_VERSION)) {
            JdbcClient publicJdbc = publicJdbc(db);
            seedLegacyProject(publicJdbc);
            // the check as 17.0.2 made it with the table; migrate drops it before the first file of this release
            publicJdbc.sql("ALTER TABLE schema_history ADD CONSTRAINT ck_schema_history_outcome "
                    + "CHECK (outcome IN ('SUCCEEDED', 'FAILED'))").update();
            publicJdbc.sql("INSERT INTO test_case (id, project_id, kind_code, kind_seq, case_no, title, purpose, test_ref_key, "
                    + "prior_id, state, version, created_by, created_at, updated_by, updated_at) VALUES ('LEGP-TC-000001', "
                    + "'legacy-p1', 'UNIT', 1, 1, 'not numbered', 'a purpose', 'LEGP-TC-000001', 'LEGP-TC-000001', 'ACTIVE', 0, "
                    + "'claude:a', :at, 'claude:a', :at)").param("at", UtcTime.toDb(T0)).update();
            JdbcClient ownerJdbc = TestSql.client(db.owner());
            List<String> tablesBefore = tablesIn(ownerJdbc, "public");
            List<String> checksBefore = checksInPublic(ownerJdbc);

            assertThatThrownBy(() -> migrator(db.owner(), SchemaProperties.DEFAULT_NAME).migrate())
                    .isInstanceOfSatisfying(InfrastructureException.class, e -> {
                        assertThat(e.code()).isEqualTo(InfrastructureCode.SCHEMA_UPGRADE_UNFINISHED);
                        assertThat(e.args()).containsExactly("1", "17.0.2");
                    });

            assertThat(tablesIn(ownerJdbc, "public")).isEqualTo(tablesBefore).contains("test_case", "schema_history");
            assertThat(checksInPublic(ownerJdbc)).isEqualTo(checksBefore).contains("ck_schema_history_outcome");
            assertThat(ledgerSchemaExists(ownerJdbc)).isFalse();
            assertThat(databaseDefaultSearchPath(ownerJdbc)).isEmpty();
            assertThat(publicJdbc.sql("SELECT MAX(version) FROM schema_history").query(Integer.class).single())
                    .isEqualTo(RELEASE_17_0_2_VERSION);
            assertThat(publicJdbc.sql("SELECT id || ':' || prior_id FROM test_case").query(String.class).list())
                    .containsExactly("LEGP-TC-000001:LEGP-TC-000001");
        }
    }

    private static List<String> checksInPublic(JdbcClient jdbc) {
        return jdbc.sql("SELECT conname FROM pg_constraint WHERE connamespace = 'public'::regnamespace AND contype = 'c' "
                + "ORDER BY conname").query((rs, _) -> rs.getString(1)).list();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9565")
    @Test
    @ExtendWith(OutputCaptureExtension.class)
    @DisplayName("a ledger that stays in public is named in a warning, and its tables are left where they are")
    void aLedgerLeftInPublicIsAWarning(CapturedOutput output) {
        try (ClonedDatabase db = TestDatabases.shared().newEmptyDatabase()) {
            JdbcClient ownerJdbc = TestSql.client(db.owner());
            ownerJdbc.sql("CREATE TABLE public.schema_history (version INTEGER)").update();

            TestSchemaServices.placement(db.owner()).place("custom_ledger", Set.of("schema_history"), () -> { });

            assertThat(tablesIn(ownerJdbc, "public")).containsExactly("schema_history");
            assertThat(tablesIn(ownerJdbc, "custom_ledger")).isEmpty();
            assertThat(output.getAll()).contains("the schema public holds a ledger of its own")
                    .contains("only the schema custom_ledger is migrated and used");
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9566")
    @Test
    @ExtendWith(OutputCaptureExtension.class)
    @DisplayName("a default search_path of the database that the placement replaces is named in a warning with the new one; the same one again is not")
    void aReplacedDefaultSearchPathIsAWarning(CapturedOutput output) {
        try (ClonedDatabase db = TestDatabases.shared().newEmptyDatabase()) {
            JdbcClient ownerJdbc = TestSql.client(db.owner());
            TestSchemaServices.placement(db.owner()).place("first_ledger", Set.of("schema_history"), () -> { });
            TestSchemaServices.placement(db.owner()).place("first_ledger", Set.of("schema_history"), () -> { });
            assertThat(output.getAll()).doesNotContain("the default search_path of the database was");

            TestSchemaServices.placement(db.owner()).place("second_ledger", Set.of("schema_history"), () -> { });

            assertThat(output.getAll())
                    .contains("the default search_path of the database was first_ledger and is now second_ledger");
            assertThat(databaseDefaultSearchPath(ownerJdbc)).containsExactly("search_path=second_ledger");
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9567")
    @Test
    @DisplayName("a new database gets every shipped file in order, with its digest in the history, the tables and codes of the product in the schema ledger, no credential salt, for the server makes its own, and that schema as its default; a schema of another program keeps its table of the same name and its row")
    void freshDatabasePlacesAllProductTablesInLedgerSchemaAndSetsDefaultSearchPath() {
        try (ClonedDatabase db = TestDatabases.shared().newEmptyDatabase()) {
            JdbcClient ownerJdbc = TestSql.client(db.owner());
            ownerJdbc.sql("CREATE SCHEMA neighbour").update();
            JdbcClient neighbour = TestSql.client(SchemaDataSource.of(db.owner(), "neighbour"));
            neighbour.sql("CREATE TABLE project (id VARCHAR(20) PRIMARY KEY, code VARCHAR(20), title VARCHAR(50), version INTEGER, "
                    + "created_by VARCHAR(20))").update();
            seedLegacyProject(neighbour);
            List<MigrationFile> shipped = MigrationFile.load(new PathMatchingResourcePatternResolver(),
                    SchemaProperties.DEFAULT_LOCATION);

            List<Integer> applied = migrator(db.owner(), SchemaProperties.DEFAULT_NAME).migrate();

            assertThat(applied).containsExactlyElementsOf(shipped.stream().map(MigrationFile::version).toList());
            assertThat(TestSchemaServices.history(SchemaDataSource.of(db.owner(), SchemaProperties.DEFAULT_NAME)).rows())
                    .containsExactlyElementsOf(shipped.stream().map(file -> new Row(file.version(), 1, file.fileName(),
                            Sha256.ofText(file.text()), T0, Outcome.SUCCEEDED)).toList());
            assertThat(ownerJdbc.sql("SELECT COUNT(*) FROM ledger.common_code").query(Integer.class).single()).isEqualTo(43);
            // a salt that came with the schema would be the same in every installation
            assertThat(ownerJdbc.sql("SELECT COUNT(*) FROM ledger.admin_session_policy WHERE credential_salt IS NULL")
                    .query(Integer.class).single()).isEqualTo(1);
            assertThat(tablesIn(ownerJdbc, "neighbour")).containsExactly("project");
            assertThat(neighbour.sql("SELECT title FROM project").query(String.class).list()).containsExactly("Legacy project");
            assertThat(tablesIn(ownerJdbc, SchemaProperties.DEFAULT_NAME)).containsExactlyInAnyOrderElementsOf(
                    SchemaCatalogTest.TABLES);
            assertThat(tablesIn(ownerJdbc, "public")).isEmpty();
            assertThat(databaseDefaultSearchPath(ownerJdbc)).containsExactly("search_path=ledger");
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9568")
    @Test
    void upgradingPublicV56InstallationMovesTablesDataAndGrantsToLedger() {
        try (ClonedDatabase db = installationInPublic(RELEASE_17_0_2_VERSION)) {
            JdbcClient ownerJdbc = TestSql.client(db.owner());
            String appUser = TestDatabases.shared().settings().appUser();
            assertThat(publicJdbc(db).sql("SELECT COUNT(*) FROM schema_history").query(Integer.class).single())
                    .isEqualTo(RELEASE_17_0_2_VERSION);
            seedLegacyProject(publicJdbc(db));
            grantExistingPublicTables(ownerJdbc, appUser);
            Set<String> publicTablesBefore = new TreeSet<>(tablesIn(ownerJdbc, "public"));
            Set<String> publicRightsBefore = tablePrivilegesIn(ownerJdbc, "public", appUser);
            assertThat(publicTablesBefore).contains("schema_history", "project");
            assertThat(publicRightsBefore).contains("project:SELECT", "schema_history:SELECT");
            // V57 drops and rebuilds oauth_pending_consent, so its grants require re-running GrantApplier.
            Set<String> movedTableRights = new TreeSet<>(publicRightsBefore);
            movedTableRights.removeIf(right -> right.startsWith("oauth_pending_consent:"));

            List<Integer> applied = migrator(db.owner(), SchemaProperties.DEFAULT_NAME).migrate();

            assertThat(applied).isNotEmpty();
            assertThat(tablesIn(ownerJdbc, "public")).isEmpty();
            assertThat(tablesIn(ownerJdbc, SchemaProperties.DEFAULT_NAME)).containsExactlyInAnyOrderElementsOf(
                    SchemaCatalogTest.TABLES);
            assertThat(ownerJdbc.sql("SELECT title FROM ledger.project WHERE id = 'legacy-p1'")
                    .query(String.class).single()).isEqualTo("Legacy project");
            assertThat(tablePrivilegesIn(ownerJdbc, SchemaProperties.DEFAULT_NAME, appUser))
                    .containsAll(movedTableRights);
            TestSchemaServices.grants(SchemaDataSource.of(db.owner(), SchemaProperties.DEFAULT_NAME)).apply(appUser);
            assertThat(tablePrivilegesIn(ownerJdbc, SchemaProperties.DEFAULT_NAME, appUser))
                    .containsAll(publicRightsBefore);
            assertThat(databaseDefaultSearchPath(ownerJdbc)).containsExactly("search_path=ledger");
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10042")
    @Test
    @DisplayName("an installation of 17.0.2 whose database and tables belong to a role that the migrating account only inherits is upgraded with its rows")
    void upgradesTablesOfARoleThatTheAccountInherits() {
        try (ClonedDatabase db = installationInPublic(RELEASE_17_0_2_VERSION)) {
            seedLegacyProject(publicJdbc(db));
            JdbcClient ownerJdbc = TestSql.client(db.owner());
            // as an installation has it whose owner is a role without login: pg_database_owner makes that role the owner of public
            ownerJdbc.sql("""
                    DO $$
                    DECLARE
                      tab RECORD;
                    BEGIN
                      EXECUTE format('ALTER DATABASE %I OWNER TO ledger_test_owner', current_database());
                      FOR tab IN SELECT tablename FROM pg_tables WHERE schemaname = 'public'
                      LOOP
                        EXECUTE format('ALTER TABLE public.%I OWNER TO ledger_test_owner', tab.tablename);
                      END LOOP;
                    END
                    $$
                    """).update();

            migrator(db.owner(), SchemaProperties.DEFAULT_NAME).migrate();

            assertThat(tablesIn(ownerJdbc, SchemaProperties.DEFAULT_NAME)).containsExactlyInAnyOrderElementsOf(
                    SchemaCatalogTest.TABLES);
            assertThat(ownerJdbc.sql("SELECT title FROM ledger.project WHERE id = 'legacy-p1'")
                    .query(String.class).single()).isEqualTo("Legacy project");
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9569")
    @Test
    void failureWhileMovingTablesRollsEverythingBackToPublic() {
        try (ClonedDatabase db = installationInPublic(RELEASE_17_0_2_VERSION)) {
            JdbcClient ownerJdbc = TestSql.client(db.owner());
            seedLegacyProject(publicJdbc(db));
            Set<String> publicTablesBefore = new TreeSet<>(tablesIn(ownerJdbc, "public"));
            assertThat(publicTablesBefore).contains("adr", "project", "schema_history");

            // Pre-create a conflicting table in ledger without schema_history so ALTER TABLE fails mid-loop.
            ownerJdbc.sql("CREATE SCHEMA ledger").update();
            ownerJdbc.sql("CREATE TABLE ledger.project (id INTEGER PRIMARY KEY)").update();

            assertThatThrownBy(() -> migrator(db.owner(), SchemaProperties.DEFAULT_NAME).migrate())
                    .isInstanceOf(DataAccessException.class);

            assertThat(tablesIn(ownerJdbc, "public")).containsExactlyInAnyOrderElementsOf(publicTablesBefore);
            assertThat(tablesIn(ownerJdbc, SchemaProperties.DEFAULT_NAME)).containsExactly("project");
            assertThat(publicJdbc(db).sql("SELECT title FROM project WHERE id = 'legacy-p1'")
                    .query(String.class).single()).isEqualTo("Legacy project");
            assertThat(databaseDefaultSearchPath(ownerJdbc)).isEmpty();
        }
    }

    /** Holds the lock of the placement in the transaction it is called in and starts two migrations, which then wait for it. */
    private static List<Future<List<Integer>>> twoMigrationsThatWaitForThisPlacement(DataSource owner, JdbcClient ownerJdbc) {
        new SchemaPlacementRepository(ownerJdbc).lock();
        List<Future<List<Integer>>> started = Stream.generate(() -> Parallel.start(
                () -> migrator(owner, SchemaProperties.DEFAULT_NAME).migrate())).limit(2).toList();
        LockWaits.awaitWaitingFor(ownerJdbc, LockWaits.backendPid(ownerJdbc), started.size());
        return started;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9803")
    @Test
    @DisplayName("two migrations that start while another one places the tables wait for it and then both end: the tables are placed once")
    void migrationsWaitForThePlacementOfAnother() throws Exception {
        try (ClonedDatabase db = TestDatabases.shared().newEmptyDatabase()) {
            DataSource owner = db.owner();
            JdbcClient ownerJdbc = TestSql.client(owner);
            TransactionTemplate placing = new TransactionTemplate(new DataSourceTransactionManager(owner));

            List<Future<List<Integer>>> migrations = placing.execute(_ -> twoMigrationsThatWaitForThisPlacement(owner, ownerJdbc));

            List<Integer> applied = new ArrayList<>();
            for (Future<List<Integer>> migration : migrations) {
                applied.addAll(migration.get(60, TimeUnit.SECONDS));
            }
            assertThat(applied).as("each version is applied by one of the two").containsExactlyInAnyOrderElementsOf(
                    MigrationFile.load(new PathMatchingResourcePatternResolver(), SchemaProperties.DEFAULT_LOCATION).stream()
                            .map(MigrationFile::version).toList());
            assertThat(tablesIn(ownerJdbc, SchemaProperties.DEFAULT_NAME)).containsExactlyInAnyOrderElementsOf(
                    SchemaCatalogTest.TABLES);
            assertThat(databaseDefaultSearchPath(ownerJdbc)).containsExactly("search_path=ledger");
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9804")
    @Test
    void namedCustomSchemaDoesNotMovePublicInstallation() {
        try (ClonedDatabase db = installationInPublic(RELEASE_17_0_2_VERSION)) {
            JdbcClient ownerJdbc = TestSql.client(db.owner());
            seedLegacyProject(publicJdbc(db));
            Set<String> publicTablesBefore = new TreeSet<>(tablesIn(ownerJdbc, "public"));

            migrator(db.owner(), "custom_ledger").migrate();

            assertThat(tablesIn(ownerJdbc, "public")).containsExactlyInAnyOrderElementsOf(publicTablesBefore);
            assertThat(publicJdbc(db).sql("SELECT title FROM project WHERE id = 'legacy-p1'")
                    .query(String.class).single()).isEqualTo("Legacy project");
            assertThat(tablesIn(ownerJdbc, "custom_ledger")).containsExactlyInAnyOrderElementsOf(
                    SchemaCatalogTest.TABLES);
            assertThat(databaseDefaultSearchPath(ownerJdbc)).containsExactly("search_path=custom_ledger");
        }
    }
}
