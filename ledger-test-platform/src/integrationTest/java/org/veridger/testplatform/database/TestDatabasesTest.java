// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.testplatform.database;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.zaxxer.hikari.HikariDataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.IntStream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.database.schema.MigrationFile;
import org.veridger.database.schema.SchemaProperties;

@VeridgerKind("INT")
class TestDatabasesTest {

    private static final TestDatabases DATABASES = TestDatabases.shared();
    private static @Nullable HikariDataSource base;

    @BeforeAll
    static void openBase() {
        DatabaseSettings settings = DATABASES.settings();
        base = Pools.open(settings, settings.baseDatabase(), settings.user(), settings.ownerPassword().orElse(null), 1,
                DatabaseSettings.USER_PROPERTY);
    }

    @AfterAll
    static void closeBase() {
        if (base != null) {
            base.close();
        }
    }

    private static JdbcClient onBase() {
        return JdbcClient.create(Objects.requireNonNull(base, "base"));
    }

    private static boolean exists(String database) {
        return onBase().sql("SELECT count(*) FROM pg_database WHERE datname = ?").param(database).query(Integer.class).single() == 1;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7508")
    @Test
    @DisplayName("a new database holds the schema of the product at the version of the newest schema file, in the schema ledger")
    void aNewDatabaseIsMigrated() {
        int newest = MigrationFile.load(new PathMatchingResourcePatternResolver(), SchemaProperties.DEFAULT_LOCATION).stream()
                .mapToInt(MigrationFile::version).max().orElseThrow();

        try (ClonedDatabase database = DATABASES.newDatabase()) {
            JdbcClient owner = JdbcClient.create(new SchemaDataSource(database.owner(), Objects.requireNonNull(database.schema(), "schema")));

            assertThat(database.schema()).isEqualTo(TestDatabases.SCHEMA);
            assertThat(owner.sql("SELECT max(version) FROM schema_history WHERE outcome = 'SUCCEEDED'").query(Integer.class).single())
                    .isEqualTo(newest);
            assertThat(owner.sql("SELECT current_setting('TimeZone')").query(String.class).single()).isEqualTo("UTC");
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7509")
    @Test
    @DisplayName("two databases are independent: a table and row written in one are absent in the other")
    void databasesAreIndependent() {
        try (ClonedDatabase first = DATABASES.newDatabase(); ClonedDatabase second = DATABASES.newDatabase()) {
            JdbcClient one = JdbcClient.create(new SchemaDataSource(first.owner(), Objects.requireNonNull(first.schema(), "schema")));
            JdbcClient two = JdbcClient.create(new SchemaDataSource(second.owner(), Objects.requireNonNull(second.schema(), "schema")));
            one.sql("CREATE TABLE probe_only_here (n integer)").update();
            one.sql("""
                    INSERT INTO project (id, code, title, next_issue_no, next_spec_no, next_task_no, version, created_by)
                    VALUES ('probe-1', 'PROBE', 'Probe', 0, 0, 0, 1, 'test:isolation')
                    """).update();

            assertThat(first.name()).isNotEqualTo(second.name());
            assertThat(one.sql("SELECT COUNT(*) FROM project").query(Integer.class).single()).isEqualTo(1);
            assertThat(two.sql("SELECT COUNT(*) FROM project").query(Integer.class).single()).isZero();
            assertThat(one.sql("SELECT COUNT(*) FROM information_schema.tables "
                    + "WHERE table_schema = current_schema() AND table_name = 'probe_only_here'")
                    .query(Integer.class).single()).isEqualTo(1);
            assertThat(two.sql("SELECT COUNT(*) FROM information_schema.tables "
                    + "WHERE table_schema = current_schema() AND table_name = 'probe_only_here'")
                    .query(Integer.class).single()).isZero();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7510")
    @Test
    @DisplayName("closing a database closes its pools and drops it; closing it twice does nothing")
    void closeDropsTheDatabase() {
        ClonedDatabase database = DATABASES.newDatabase();
        String name = database.name();
        JdbcClient.create(database.owner()).sql("SELECT 1").query(Integer.class).single();
        assertThat(exists(name)).isTrue();
        assertThat(DATABASES.openDatabases()).contains(name);

        database.close();
        database.close();

        assertThat(exists(name)).isFalse();
        assertThat(DATABASES.openDatabases()).doesNotContain(name);
        assertThatThrownBy(database::owner).isInstanceOf(IllegalStateException.class).hasMessageContaining("closed");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7511")
    @Test
    @DisplayName("only the owner and the application account may connect: PUBLIC holds no right on a new database")
    void onlyTheTwoAccountsMayConnect() throws SQLException {
        DatabaseSettings settings = DATABASES.settings();
        try (ClonedDatabase database = DATABASES.newDatabase()) {
            String acl = onBase().sql("SELECT datacl::text FROM pg_database WHERE datname = ?").param(database.name())
                    .query(String.class).single();

            assertThat(acl).doesNotContain("{=").doesNotContain(",=").contains(settings.appUser() + "=c/");
            try (Connection app = database.app().getConnection()) {
                assertThat(app.getMetaData().getUserName()).isEqualTo(settings.appUser());
            }
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7512")
    @Test
    @DisplayName("an empty database has no schema of the product and the encoding and collation of the base database")
    void anEmptyDatabaseHasTheLocaleOfTheBase() {
        String locale = "SELECT pg_encoding_to_char(encoding) || '/' || datcollate || '/' || datctype FROM pg_database WHERE datname = ?";
        try (ClonedDatabase database = DATABASES.newEmptyDatabase()) {
            JdbcClient owner = JdbcClient.create(database.owner());

            assertThat(database.schema()).isNull();
            assertThat(owner.sql("SELECT count(*) FROM information_schema.schemata WHERE schema_name = ?").param(TestDatabases.SCHEMA)
                    .query(Integer.class).single()).isZero();
            assertThat(onBase().sql(locale).param(database.name()).query(String.class).single())
                    .isEqualTo(onBase().sql(locale).param(DATABASES.settings().baseDatabase()).query(String.class).single());
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7513")
    @Test
    @DisplayName("the template is named after the digest of the schema files, built once and reused: another JVM's view copies the same one")
    void theTemplateIsReused() {
        String template = DATABASES.template();
        Long oid = onBase().sql("SELECT oid FROM pg_database WHERE datname = ?").param(template).query(Long.class).single();

        TestDatabases other = new TestDatabases(DATABASES.settings());
        try (ClonedDatabase copy = other.newDatabase()) {
            assertThat(copy.name()).startsWith(DATABASES.settings().baseDatabase() + "_c");
            assertThat(other.template()).isEqualTo(template);
            assertThat(template).isEqualTo(DATABASES.settings().baseDatabase() + "_tpl_" + TestDatabases.schemaDigest());
            assertThat(onBase().sql("SELECT oid FROM pg_database WHERE datname = ?").param(template).query(Long.class).single())
                    .isEqualTo(oid);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10041")
    @Test
    @DisplayName("a database whose rights cannot be set is dropped again: nothing is left of it, and the failure names the reason")
    void aDatabaseThatCannotBeFinishedIsDropped() {
        DatabaseSettings real = DATABASES.settings();
        TestDatabases broken = new TestDatabases(new DatabaseSettings(real.url(), real.user(), "ledger_no_such_account",
                real.ownerPasswordFile(), real.appPasswordFile()));

        assertThatThrownBy(() -> broken.newEmptyDatabase().close()).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("ledger_no_such_account").satisfies(failure -> {
                    assertThat(failure.getSuppressed()).isEmpty();
                    Matcher name = Pattern.compile(real.baseDatabase() + "_c\\d{14}_[0-9a-f]{8}").matcher(failure.getMessage());
                    assertThat(name.find()).as("the message names the database").isTrue();
                    assertThat(exists(name.group())).isFalse();
                });
        assertThat(broken.openDatabases()).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7514")
    @Test
    @DisplayName("the sweep drops a copy of an earlier run and the template of other schema files, and keeps a young copy and the current template")
    void theSweepDropsLeftovers() {
        // Use an isolated database prefix so a concurrent test JVM sweeping the shared prefix cannot remove the fixtures.
        TestDatabases.SweepFixture closed;
        try (TestDatabases.SweepFixture fixture = DATABASES.createSweepFixture(Duration.ofHours(3))) {
            closed = fixture;
            List<String> dropped = fixture.isolated().sweep(Duration.ofHours(2));

            assertThat(dropped).contains(fixture.oldCopy(), fixture.otherTemplate())
                    .doesNotContain(fixture.youngCopy(), fixture.currentTemplate());
            assertThat(exists(fixture.oldCopy())).isFalse();
            assertThat(exists(fixture.otherTemplate())).isFalse();
            assertThat(exists(fixture.youngCopy())).isTrue();
            assertThat(exists(fixture.currentTemplate())).isTrue();
        }
        assertThat(exists(closed.youngCopy())).isFalse();
        assertThat(exists(closed.currentTemplate())).isFalse();
        assertThatThrownBy(() -> closed.isolated().openAdminPool()).as("the pool of the fixture is closed with it")
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("closed");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7515")
    @Test
    @DisplayName("a copy takes a fraction of the time of the migration it replaces (printed, not asserted: the time is the machine's)")
    void copyTimeIsPrinted() {
        DATABASES.template();
        long started = System.nanoTime();
        int copies = 5;
        for (int i = 0; i < copies; i++) {
            try (ClonedDatabase database = DATABASES.newDatabase()) {
                JdbcClient.create(database.owner()).sql("SELECT 1").query(Integer.class).single();
            }
        }
        long perCopy = (System.nanoTime() - started) / 1_000_000 / copies;

        started = System.nanoTime();
        try (ClonedDatabase empty = DATABASES.newEmptyDatabase()) {
            SchemaServices.migrator(new SchemaDataSource(empty.owner(), "ledger"),
                    new SchemaProperties(SchemaProperties.DEFAULT_LOCATION, true, "ledger"), java.time.Clock.systemUTC()).migrate();
        }
        long migration = (System.nanoTime() - started) / 1_000_000;
        System.err.println("TEST-DATABASE-TIMING copy+connect+drop=" + perCopy + "ms emptyDatabase+migration+drop=" + migration + "ms");
        assertThat(perCopy).isPositive();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7516")
    @Test
    @DisplayName("a database at a version holds exactly the schema files up to it, from a template named after that version and the digest "
            + "of those files; a version without a template (none, the newest or beyond) is refused")
    void aDatabaseAtAVersionHoldsTheFilesUpToIt() {
        int newest = TestDatabases.newestVersion();
        int last = newest - 1;

        try (ClonedDatabase database = DATABASES.newDatabaseAt(last)) {
            JdbcClient owner = JdbcClient.create(new SchemaDataSource(database.owner(), Objects.requireNonNull(database.schema(), "schema")));

            assertThat(owner.sql("SELECT version FROM schema_history WHERE outcome = 'SUCCEEDED' ORDER BY version").query(Integer.class)
                    .list()).containsExactlyElementsOf(IntStream.rangeClosed(1, last).boxed().toList());
            assertThat(exists(DATABASES.settings().baseDatabase() + "_tpv" + last + "_" + TestDatabases.schemaDigest(last))).isTrue();
            assertThat(TestDatabases.schemaDigest(last)).isNotEqualTo(TestDatabases.schemaDigest());
        }
        for (int none : new int[] {0, newest, newest + 1}) {
            assertThatThrownBy(() -> DATABASES.newDatabaseAt(none).close()).as("%d", none).isInstanceOf(IllegalArgumentException.class);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7517")
    @Test
    @DisplayName("a template of a version is kept by the sweep while its files are those on the class path; one of other files is dropped")
    void theSweepKeepsTheTemplatesOfTheCurrentFiles() {
        int last = TestDatabases.newestVersion() - 1;
        DATABASES.newDatabaseAt(last).close();
        String current = DATABASES.settings().baseDatabase() + "_tpv" + last + "_" + TestDatabases.schemaDigest(last);
        String stale = DATABASES.createStaleVersionTemplate(last);

        List<String> dropped = DATABASES.sweep(TestDatabases.LEFTOVER_AGE);

        assertThat(dropped).contains(stale).doesNotContain(current);
        assertThat(exists(current)).isTrue();
        assertThat(exists(stale)).isFalse();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7518")
    @Test
    @DisplayName("a pool of its own runs its sessions in the zone asked for; a text that is no zone name is refused")
    void aPoolOfItsOwnRunsInItsZone() {
        try (ClonedDatabase database = DATABASES.newDatabase(); var seoul = database.newOwnerPool("Asia/Seoul")) {
            assertThat(JdbcClient.create(seoul).sql("SELECT current_setting('TimeZone')").query(String.class).single())
                    .isEqualTo("Asia/Seoul");
            assertThat(seoul.getMaximumPoolSize()).isEqualTo(ClonedDatabase.EXTRA_POOL_SIZE);
            assertThatThrownBy(() -> database.newOwnerPool("UTC'; DROP")).isInstanceOf(IllegalArgumentException.class);
        }
    }
}
