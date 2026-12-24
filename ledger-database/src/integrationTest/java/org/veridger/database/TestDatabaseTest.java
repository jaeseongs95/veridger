// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.zaxxer.hikari.HikariConfig;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.database.support.Databases;
import org.veridger.database.support.LedgerDatabaseExtension;
import org.veridger.testing.database.TestDatabase;
import org.veridger.testing.database.TestDatabaseSettings;
import org.veridger.testing.database.TestSchema;

/**
 * Verifies that tests run against the local PostgreSQL instance and that the schema of a test exists while it runs and is
 * gone after. The credentials come from a file by its path, and the application account is never replaced by the owner
 * account.
 */
@VeridgerKind("INT")
@ExtendWith(LedgerDatabaseExtension.class)
class TestDatabaseTest {

    /** A made-up value that stands for a password in the tests of the file reading (it opens nothing). */
    private static final String FILE_VALUE = "value-of-the-file-1";

    @TempDir
    Path temp;

    private static TestDatabaseSettings settings(Map<String, String> properties) {
        return TestDatabaseSettings.from(properties::get);
    }

    private static Map<String, String> base() {
        Map<String, String> properties = new HashMap<>();
        properties.put(TestDatabaseSettings.URL_PROPERTY, "jdbc:postgresql://127.0.0.1:1/none");
        properties.put(TestDatabaseSettings.USER_PROPERTY, "owner");
        properties.put(TestDatabaseSettings.APP_USER_PROPERTY, "app");
        return properties;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0180")
    @Test
    @DisplayName("TDB-001 the tests run on PostgreSQL 18 or later, in the database of the configured URL")
    void theTestDatabaseIsPostgreSql() throws SQLException {
        TestDatabase database = TestDatabase.shared();
        try (Connection connection = database.pool().getConnection()) {
            DatabaseMetaData meta = connection.getMetaData();
            assertThat(meta.getDatabaseProductName()).isEqualTo("PostgreSQL");
            assertThat(meta.getDatabaseMajorVersion()).isGreaterThanOrEqualTo(18);
            String url = database.settings().url();
            String name = url.substring(url.lastIndexOf('/') + 1).split("\\?")[0];
            assertThat(connection.getCatalog()).isEqualTo(name);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0182")
    @Test
    @DisplayName("TDB-002 a schema of the test support exists while its test runs and is gone after the drop")
    void aSchemaLivesOnlyAsLongAsItsTest(Databases databases) {
        TestDatabase database = databases.database();
        TestSchema schema = databases.newSchema();
        assertThat(database.exists(schema.name())).isTrue();
        assertThat(database.testSchemas()).contains(schema.name());

        schema.close();

        assertThat(database.exists(schema.name())).as("dropped by the end of its test").isFalse();
        assertThat(database.testSchemas()).doesNotContain(schema.name());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0183")
    @Test
    @DisplayName("TDB-002 the sweep drops a schema of the name pattern older than the cutoff and keeps younger or actively locked ones")
    void theSweepDropsOnlyTheOldLeftovers(Databases databases) throws Exception {
        TestDatabase database = databases.database();
        Duration cutoff = TestDatabase.LEFTOVER_AGE;
        TestSchema young = databases.newSchema();

        // the sweep drops the old schema; closing it after that is a drop of a schema that is gone, which ends quietly
        try (TestSchema old = database.newSchema(Instant.now().minus(cutoff.plus(Duration.ofHours(1))));
                TestSchema oldButActive = database.newSchema(Instant.now().minus(cutoff.plus(Duration.ofHours(1))));
                Connection holder = database.pool().getConnection()) {
            holder.setAutoCommit(false);
            try (Statement st = holder.createStatement()) {
                st.execute("CREATE TABLE " + oldButActive.name() + ".probe (id INT)");
            }
            List<String> dropped = database.sweep(cutoff);
            holder.rollback();

            assertThat(dropped).contains(old.name()).doesNotContain(young.name(), oldButActive.name());
            assertThat(database.exists(old.name())).isFalse();
            assertThat(database.exists(oldButActive.name())).isTrue();
            assertThat(database.exists(young.name())).isTrue();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0178")
    @Test
    @DisplayName("TDB-003 a password file set by its path gives the pool its first line (without the line break); no path sets no password")
    void thePasswordComesFromTheFileOrFromNowhere() throws IOException {
        Path owner = temp.resolve("owner.pw");
        Files.writeString(owner, FILE_VALUE + "\r\n", StandardCharsets.UTF_8);
        Path app = temp.resolve("app.pw");
        Files.writeString(app, "other-" + FILE_VALUE, StandardCharsets.UTF_8);
        Map<String, String> properties = base();
        properties.put(TestDatabaseSettings.OWNER_PASSWORD_FILE_PROPERTY, owner.toString());
        properties.put(TestDatabaseSettings.APP_PASSWORD_FILE_PROPERTY, app.toString());
        TestDatabaseSettings withFiles = settings(properties);

        assertThat(withFiles.ownerPassword()).contains(FILE_VALUE);
        assertThat(withFiles.appPassword()).contains("other-" + FILE_VALUE);
        HikariConfig config = TestDatabase.config(withFiles, withFiles.user(), withFiles.ownerPassword().orElse(null), 1,
                "UTC");
        assertThat(config.getPassword()).isEqualTo(FILE_VALUE);

        TestDatabaseSettings without = settings(base());
        assertThat(without.ownerPassword()).isEmpty();
        assertThat(without.appPassword()).isEmpty();
        HikariConfig none = TestDatabase.config(without, without.user(), without.ownerPassword().orElse(null), 1, "UTC");
        assertThat(none.getPassword()).as("no password: the driver falls back to the pass file of the user").isNull();
        assertThat(none.getUsername()).isEqualTo("owner");
        // the settings print no path content and no password
        assertThat(withFiles.toString()).doesNotContain(FILE_VALUE);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0179")
    @Test
    @DisplayName("TDB-003 a missing, an unreadable or an empty password file fails with a message that names the property and the path and never the content")
    void aBadPasswordFileNamesThePropertyAndThePath() throws IOException {
        Path missing = temp.resolve("missing.pw");
        Map<String, String> properties = base();
        properties.put(TestDatabaseSettings.OWNER_PASSWORD_FILE_PROPERTY, missing.toString());
        assertThatThrownBy(() -> settings(properties).ownerPassword()).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining(TestDatabaseSettings.OWNER_PASSWORD_FILE_PROPERTY)
                .hasMessageContaining(missing.toString());

        Path empty = Files.writeString(temp.resolve("empty.pw"), "\n", StandardCharsets.UTF_8);
        properties.put(TestDatabaseSettings.OWNER_PASSWORD_FILE_PROPERTY, empty.toString());
        assertThatThrownBy(() -> settings(properties).ownerPassword()).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining(TestDatabaseSettings.OWNER_PASSWORD_FILE_PROPERTY)
                .hasMessageContaining(empty.toString());

        // a directory cannot be read as a file: the message names the property and the path, with the cause attached
        properties.put(TestDatabaseSettings.OWNER_PASSWORD_FILE_PROPERTY, temp.toString());
        assertThatThrownBy(() -> settings(properties).ownerPassword()).hasMessageContaining(
                TestDatabaseSettings.OWNER_PASSWORD_FILE_PROPERTY).hasMessageContaining(temp.toString()).hasCauseInstanceOf(
                IOException.class);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0184")
    @Test
    @DisplayName("TDB-004 an application account that cannot log in fails the test with a message that names the property; the owner account is not used instead")
    void anApplicationAccountThatCannotLogInFailsClearly() {
        TestDatabaseSettings real = TestDatabaseSettings.fromSystemProperties();
        TestDatabaseSettings broken = new TestDatabaseSettings(real.url(), real.user(), "ledger_no_such_account",
                real.ownerPasswordFile(), real.appPasswordFile());
        TestDatabase database = new TestDatabase(broken);

        assertThatThrownBy(database::appPool).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining(TestDatabaseSettings.APP_USER_PROPERTY)
                .hasMessageContaining("ledger_no_such_account");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0181")
    @Test
    @DisplayName("TDB-005 a drop of a schema that another session drops at the same time ends without an error: two test JVMs sweep the same leftover")
    void aDropRacingAnotherDropOfTheSameSchemaEndsQuietly(Databases databases) throws Exception {
        TestDatabase database = databases.database();
        // both drops end the schema; closing it after that is a drop of a schema that is gone, which ends quietly
        try (TestSchema leftover = database.newSchema(
                Instant.now().minus(TestDatabase.LEFTOVER_AGE.plus(Duration.ofHours(1))))) {
            String name = leftover.name();
            try (Connection other = database.pool().getConnection()) {
                other.setAutoCommit(false);
                try (Statement statement = other.createStatement()) {
                    // the other JVM has dropped the schema and not yet committed: the schema is still visible to this one
                    statement.execute("DROP SCHEMA " + name + " CASCADE");
                }
                CompletableFuture<Void> drop = CompletableFuture.runAsync(() -> database.drop(name));
                awaitLockWait(database, name, drop);
                other.commit();
                drop.get(60, TimeUnit.SECONDS);
            }
            assertThat(database.exists(name)).isFalse();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9824")
    @Test
    @DisplayName("TDB-005 the sweep does not wait for a session that holds a lock of an old schema which neither its statement nor a lock of a table shows: the schema stays, and a later sweep drops it")
    void theSweepLeavesASchemaThatIsLockedMeanwhile(Databases databases) throws Exception {
        TestDatabase database = databases.database();
        Duration cutoff = TestDatabase.LEFTOVER_AGE;
        try (TestSchema old = database.newSchema(Instant.now().minus(cutoff.plus(Duration.ofHours(1))));
                Connection holder = database.pool().getConnection()) {
            holder.setAutoCommit(false);
            try (PreparedStatement name = holder.prepareStatement("SELECT set_config('ledger.held_schema', ?, true)");
                    Statement statement = holder.createStatement()) {
                name.setString(1, old.name());
                name.execute();
                statement.execute("DO $$ BEGIN EXECUTE format('COMMENT ON SCHEMA %I IS ''held''', "
                        + "current_setting('ledger.held_schema')); END $$");
                // the session now shows this statement, which does not name the schema whose lock it still holds
                statement.execute("SELECT 1");
            }

            List<String> dropped = CompletableFuture.supplyAsync(() -> database.sweep(cutoff)).get(30, TimeUnit.SECONDS);

            assertThat(dropped).doesNotContain(old.name());
            assertThat(database.exists(old.name())).isTrue();
            holder.rollback();
            assertThat(database.sweep(cutoff)).contains(old.name());
            assertThat(database.exists(old.name())).isFalse();
        }
    }

    /** Waits until a session waits for a lock in a drop of the schema (or the drop already ended, which the caller sees). */
    private static void awaitLockWait(TestDatabase database, String name, CompletableFuture<Void> drop) throws SQLException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
        try (Connection watcher = database.pool().getConnection();
                PreparedStatement waiting = watcher.prepareStatement("SELECT COUNT(*) FROM pg_locks l"
                        + " JOIN pg_namespace n ON n.oid = l.objid"
                        + " WHERE l.locktype = 'object'"
                        + " AND l.classid = 'pg_namespace'::regclass"
                        + " AND NOT l.granted"
                        + " AND n.nspname = ?")) {
            waiting.setString(1, name);
            while (!drop.isDone() && System.nanoTime() < deadline) {
                try (ResultSet count = waiting.executeQuery()) {
                    count.next();
                    if (count.getLong(1) > 0) {
                        return;
                    }
                }
                Thread.onSpinWait();
            }
        }
        assertThat(drop.isDone()).as("the drop neither waited for the lock nor ended").isTrue();
    }
}
