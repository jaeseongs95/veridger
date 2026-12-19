// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import javax.sql.DataSource;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.veridger.database.driver.BackupConnections;
import org.veridger.database.driver.DriverLoader;
import org.veridger.database.driver.DriverRegistration;
import org.veridger.database.driver.DriverLoaders;
import org.veridger.database.driver.RegisteredDriver;
import org.veridger.database.repository.CriterionVersionArchiveRepository;
import org.veridger.database.repository.CriterionVersionArchiveRepository.Archived;
import org.veridger.database.repository.CriterionVersionArchiveRepository.SourceKind;
import org.veridger.database.repository.CriterionVersionBackupRepository;
import org.veridger.database.repository.CriterionVersionBackupRepository.BackupLink;
import org.veridger.database.schema.GrantApplier;
import org.veridger.database.schema.MigrationFile;
import org.veridger.database.schema.SchemaMigrator;
import org.veridger.database.schema.SchemaProperties;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;
import org.veridger.domain.rule.OwnerAction;
import org.veridger.database.support.UpgradeSchema;
import org.veridger.database.support.LedgerDatabaseExtension;
import org.veridger.testing.database.PostgresDriver;
import org.veridger.testing.database.TestDatabase;
import org.veridger.testing.database.TestDriverRegistration;
import org.veridger.testing.database.TestSchema;
import org.veridger.testing.database.TestSchemaServices;

/**
 * CVL-01 .. CVL-08: the read-only archive of the 12.x links of a release criterion to another version (V39) and the reads that
 * fill it, on the PostgreSQL of the test PC, each case in schemas of its own: the upgrade of a V38 database keeps its rows and
 * makes the shared audit CHECK take the two new operations, the table keeps its own rules, the application account may only
 * read it, the archive repository reads and writes what it is given, and the copy of a database from before the upgrade
 * (schema V31) is read over one read-only connection of the registered driver.
 */
@ExtendWith(LedgerDatabaseExtension.class)
class CriterionVersionArchiveTest {

    private static final Instant T0 = Instant.parse("2026-12-07T10:00:00Z");

    @TempDir
    Path temp;

    private Path shippedFilesUpTo(int version) throws IOException {
        Path dir = Files.createDirectories(temp.resolve("up-to-" + version));
        for (MigrationFile file : MigrationFile.load(new PathMatchingResourcePatternResolver(),
                SchemaProperties.DEFAULT_LOCATION)) {
            if (file.version() <= version) {
                Files.writeString(dir.resolve(file.fileName()), file.text(), StandardCharsets.UTF_8);
            }
        }
        return dir;
    }

    private static SchemaMigrator migrator(DataSource owner, Path files) {
        return TestSchemaServices.migrator(owner, new SchemaProperties(files.toUri().toString(), true, null),
                Clock.fixed(T0, ZoneOffset.UTC));
    }

    private static void seedLedger(JdbcClient jdbc) {
        jdbc.sql("""
                INSERT INTO project (id, code, title, next_issue_no, next_spec_no, next_task_no, version, created_by)
                VALUES ('alpha', 'ALPHA', 'Alpha', 0, 0, 0, 1, 'user:owner'),
                       ('beta', 'BETA', 'Beta', 0, 0, 0, 1, 'user:owner')
                """).update();
        jdbc.sql("""
                INSERT INTO milestone (id, project_id, name, status, sort_order)
                VALUES ('v-1', 'alpha', '1.0', 'ACTIVE', 1), ('v-2', 'alpha', '2.0', 'ACTIVE', 2),
                       ('b-1', 'beta', '1.0', 'ACTIVE', 1)
                """).update();
        jdbc.sql("""
                INSERT INTO milestone_criterion (id, id_key, project_id, milestone_id, code, criterion_text, state, version,
                                                 created_by)
                VALUES ('ALPHA-C-1', 'ALPHA-C-1', 'alpha', 'v-1', 'G1', 'gate', 'UNKNOWN', 1, 'claude:a')
                """).update();
    }

    private static int insertArchive(JdbcClient jdbc, String project, String criterion, String name, String milestone,
            String source, Long history) {
        return jdbc.sql("INSERT INTO criterion_version_link (project_id, criterion_id, version_name, version_id, "
                + "milestone_id, source_kind, history_id, restored_at, restored_by) VALUES (:p, :c, :n, :vid, :m, :s, :h, "
                + ":at, 'cli:alice')")
                .param("p", project).param("c", criterion).param("n", name).param("vid", milestone).param("m", milestone)
                .param("s", source).param("h", history).param("at", Timestamp.from(T0)).update();
    }

    private static int insertAudit(JdbcClient jdbc, long id, String operation) {
        return jdbc.sql("INSERT INTO owner_audit (id, occurred_at, actor, operation, subject) VALUES (:id, :at, 'cli:alice', "
                + ":op, 'subject')").param("id", id).param("at", Timestamp.from(T0)).param("op", operation).update();
    }

    @Test
    @DisplayName("CVL-01: a V38 database with projects, milestones, a criterion and audit rows migrates to V39 with every row unchanged and an empty archive; the audit CHECK written again takes every earlier operation and the two new ones (CRIT_LINK_RESTORED, CRIT_LINK_DISCARDED) and refuses an unknown one")
    void anEarlierDatabaseMigratesAndTheAuditCheckTakesTheNewOperations() throws IOException {
        try (UpgradeSchema schema = UpgradeSchema.at(38)) {
            DataSource owner = schema.dataSource();
            JdbcClient jdbc = JdbcClient.create(owner);
            seedLedger(jdbc);
            long id = 100;
            List<OwnerAction> v38Actions = List.of(
                    OwnerAction.GRANT_ISSUED, OwnerAction.GRANT_REVOKED, OwnerAction.SESSION_ALIAS_SET,
                    OwnerAction.KEY_REGISTERED, OwnerAction.KEY_REPLACED, OwnerAction.KEY_REVOKED,
                    OwnerAction.HOST_KEY_REGISTERED, OwnerAction.HOST_KEY_REVOKED,
                    OwnerAction.TOKEN_ISSUED, OwnerAction.TOKEN_REVOKED, OwnerAction.CODE_SET,
                    OwnerAction.PROJECT_ADDED, OwnerAction.PROJECT_RENAMED, OwnerAction.PROJECT_EDITED,
                    OwnerAction.MILESTONE_CLOSED, OwnerAction.MILESTONE_ARCHIVED, OwnerAction.MILESTONE_RESTORED,
                    OwnerAction.MILESTONE_RENAMED, OwnerAction.DRIVER_REGISTERED, OwnerAction.IMPORT,
                    OwnerAction.PASSKEY_CODE_ISSUED, OwnerAction.PASSKEY_REGISTERED, OwnerAction.PASSKEY_REVOKED,
                    OwnerAction.PASSKEY_RESET, OwnerAction.ATTACHMENT_REKEY, OwnerAction.ATTACHMENT_LOCATION,
                    OwnerAction.ATTACHMENT_LIMIT, OwnerAction.ORPHANS_PURGED, OwnerAction.SESSION_POLICY_SET,
                    OwnerAction.SESSION_REVOKED, OwnerAction.SESSION_REVOKED_ALL, OwnerAction.SESSION_COMPROMISE,
                    OwnerAction.OAUTH_CLIENT_ADDED, OwnerAction.OAUTH_CLIENT_REVOKED,
                    OwnerAction.OAUTH_GRANT_ISSUED, OwnerAction.OAUTH_GRANT_REVOKED,
                    OwnerAction.OAUTH_KEY_RETIRED, OwnerAction.SIGN_IN_CHANGED);
            List<String> earlier = new ArrayList<>();
            for (OwnerAction action : v38Actions) {
                earlier.add(action.name());
                assertThat(insertAudit(jdbc, id++, action.name())).as(action.name()).isEqualTo(1);
            }
            long newBefore = id;
            assertThatThrownBy(() -> insertAudit(jdbc, newBefore, "CRIT_LINK_RESTORED"))
                    .as("V38 does not know the operation yet").isInstanceOf(DataIntegrityViolationException.class);
            List<String> before = rows(jdbc, "SELECT id, operation FROM owner_audit ORDER BY id");

            assertThat(migrator(owner, shippedFilesUpTo(39)).migrate()).containsExactly(39);

            assertThat(rows(jdbc, "SELECT id, operation FROM owner_audit ORDER BY id")).isEqualTo(before)
                    .hasSize(earlier.size());
            assertThat(rows(jdbc, "SELECT id, project_id, name FROM milestone ORDER BY id"))
                    .containsExactly("b-1,beta,1.0", "v-1,alpha,1.0", "v-2,alpha,2.0");
            assertThat(jdbc.sql("SELECT COUNT(*) FROM criterion_version_link").query(Long.class).single()).isZero();
            for (String operation : List.of("CRIT_LINK_RESTORED", "CRIT_LINK_DISCARDED")) {
                assertThat(insertAudit(jdbc, id++, operation)).as(operation).isEqualTo(1);
            }
            for (String operation : earlier) {
                assertThat(insertAudit(jdbc, id++, operation)).as(operation).isEqualTo(1);
            }
            long unknown = id;
            assertThatThrownBy(() -> insertAudit(jdbc, unknown, "CRIT_LINK_MOVED"))
                    .isInstanceOf(DataIntegrityViolationException.class);
        }
    }

    @Test
    @DisplayName("CVL-02: the archive keeps its rules by itself: one row per project, criterion and version name; the criterion, the project and a milestone of that same project must exist; the source is BACKUP (no history row) or HISTORY_KEEP / HISTORY (with one); the version name is not empty")
    void theArchiveKeepsItsRules() throws IOException {
        try (UpgradeSchema schema = UpgradeSchema.at(39)) {
            DataSource owner = schema.dataSource();
            JdbcClient jdbc = JdbcClient.create(owner);
            seedLedger(jdbc);
            assertThat(insertArchive(jdbc, "alpha", "ALPHA-C-1", "2.0", "v-2", "BACKUP", null)).isEqualTo(1);
            assertThat(insertArchive(jdbc, "alpha", "ALPHA-C-1", "2.0-rc", "v-2", "HISTORY_KEEP", 7L)).isEqualTo(1);
            assertThat(insertArchive(jdbc, "alpha", "ALPHA-C-1", "1.5", "v-2", "HISTORY", 8L)).isEqualTo(1);

            Map<String, Runnable> refused = new TreeMap<>();
            refused.put("same project, criterion and name", () -> insertArchive(jdbc, "alpha", "ALPHA-C-1", "2.0", "v-1",
                    "HISTORY", 9L));
            refused.put("unknown criterion", () -> insertArchive(jdbc, "alpha", "ALPHA-C-404", "3.0", "v-2", "BACKUP",
                    null));
            refused.put("unknown project", () -> insertArchive(jdbc, "gamma", "ALPHA-C-1", "3.0", "v-2", "BACKUP", null));
            refused.put("milestone of another project", () -> insertArchive(jdbc, "alpha", "ALPHA-C-1", "3.0", "b-1",
                    "BACKUP", null));
            refused.put("unknown milestone", () -> insertArchive(jdbc, "alpha", "ALPHA-C-1", "3.0", "v-404", "BACKUP",
                    null));
            refused.put("unknown source", () -> insertArchive(jdbc, "alpha", "ALPHA-C-1", "3.0", "v-2", "COPY", null));
            refused.put("backup with a history row", () -> insertArchive(jdbc, "alpha", "ALPHA-C-1", "3.0", "v-2", "BACKUP",
                    5L));
            refused.put("history without a history row", () -> insertArchive(jdbc, "alpha", "ALPHA-C-1", "3.0", "v-2",
                    "HISTORY", null));
            refused.put("empty version name", () -> insertArchive(jdbc, "alpha", "ALPHA-C-1", "", "v-2", "BACKUP", null));
            refused.forEach((what, insert) -> assertThatThrownBy(insert::run).as(what)
                    .isInstanceOf(DataIntegrityViolationException.class));
            assertThat(jdbc.sql("SELECT COUNT(*) FROM criterion_version_link").query(Long.class).single()).isEqualTo(3);
        }
    }

    @Test
    @DisplayName("CVL-03: after the upgrade of a granted V38 database the application account has no right on the archive until the grant step runs; then it has SELECT on it and nothing else (it cannot insert, change or delete a row), and its rights on every earlier table are those it had before")
    void theApplicationAccountMayOnlyReadTheArchive() throws IOException {
        TestDatabase database = TestDatabase.shared();
        String account = database.settings().appUser();
        try (UpgradeSchema schema = UpgradeSchema.at(38)) {
            schema.allowUsage(account);
            DataSource owner = schema.dataSource();
            JdbcClient jdbc = JdbcClient.create(owner);
            // the grants of an installation before this file: the lines of the template for the tables that V38 has
            grantExisting(jdbc, account);
            Map<String, TreeSet<String>> before = rights(jdbc, schema.name(), account);
            assertThat(before).containsKey("milestone_criterion").doesNotContainKey("criterion_version_link");

            migrator(owner, shippedFilesUpTo(39)).migrate();
            assertThat(rights(jdbc, schema.name(), account)).as("the migration grants nothing").isEqualTo(before);

            // the grant template is that of the latest schema, which the operator's step runs after every file is applied
            migrator(owner, shippedFilesUpTo(Integer.MAX_VALUE)).migrate();
            new GrantApplier(owner).apply(account);
            Map<String, TreeSet<String>> expected = new TreeMap<>(before);
            expected.put("criterion_version_link", new TreeSet<>(List.of("SELECT")));
            Map<String, TreeSet<String>> after = rights(jdbc, schema.name(), account);
            after.keySet().retainAll(expected.keySet());
            assertThat(after).isEqualTo(expected);

            seedLedger(jdbc);
            insertArchive(jdbc, "alpha", "ALPHA-C-1", "2.0", "v-2", "BACKUP", null);
            JdbcClient app = JdbcClient.create(schema.app());
            assertThat(app.sql("SELECT version_name FROM criterion_version_link").query(String.class).list())
                    .containsExactly("2.0");
            for (String sql : List.of(
                    "INSERT INTO criterion_version_link SELECT * FROM criterion_version_link WHERE 1 = 0",
                    "UPDATE criterion_version_link SET milestone_id = 'v-1'",
                    "DELETE FROM criterion_version_link",
                    "TRUNCATE TABLE criterion_version_link")) {
                assertRefused(app, sql);
            }
            assertThat(jdbc.sql("SELECT milestone_id FROM criterion_version_link").query(String.class).list())
                    .containsExactly("v-2");
        }
    }

    /** The statement is refused for want of a right (SQL state 42501, insufficient privilege), not for anything else. */
    private static void assertRefused(JdbcClient app, String sql) {
        assertThatThrownBy(() -> app.sql(sql).update()).as(sql)
                .isInstanceOfSatisfying(org.springframework.dao.DataAccessException.class, refused -> assertThat(
                        ((SQLException) refused.getMostSpecificCause()).getSQLState()).as(sql).isEqualTo("42501"));
    }

    @Test
    @DisplayName("CVL-04: the archive repository inserts a row with every value, reads it back by project and by criterion, tells whether a row of a key exists (case of the name included), and reads the criterion LINK / UNLINK history rows in order, of one project or of all; audited() finds an audit row only of its operation and exact subject")
    void theArchiveRepositoryReadsAndWritesWhatItIsGiven() throws IOException {
        try (UpgradeSchema schema = UpgradeSchema.at(39)) {
            DataSource owner = schema.dataSource();
            JdbcClient jdbc = JdbcClient.create(owner);
            seedLedger(jdbc);
            CriterionVersionArchiveRepository archive = new CriterionVersionArchiveRepository(jdbc);
            Archived kept = new Archived("alpha", "ALPHA-C-1", "2.0", "v-2", "v-2", SourceKind.HISTORY_KEEP, 41L,
                    T0.plusNanos(1_000), "cli:alice");
            Archived backup = new Archived("alpha", "ALPHA-C-1", "2.0-rc", null, "v-2", SourceKind.BACKUP, null, T0,
                    "cli:bob");
            archive.insert(kept);
            archive.insert(backup);

            assertThat(archive.archived(null)).containsExactly(kept, backup);
            assertThat(archive.archived("alpha")).containsExactly(kept, backup);
            assertThat(archive.archived("beta")).isEmpty();
            assertThat(archive.archivedOf(List.of("ALPHA-C-1", "ALPHA-C-404"))).containsOnlyKeys("ALPHA-C-1")
                    .containsEntry("ALPHA-C-1", List.of(kept, backup));
            assertThat(archive.exists("alpha", "ALPHA-C-1", "2.0")).isTrue();
            assertThat(archive.exists("alpha", "ALPHA-C-1", "2.0-RC")).isFalse();
            assertThat(archive.exists("beta", "ALPHA-C-1", "2.0")).isFalse();

            history(jdbc, 5, "alpha", "CRITERION", "LINK", "{\"project_version\":[null,\"2.0\"]}");
            history(jdbc, 6, "beta", "CRITERION", "UNLINK", "{\"project_version\":[\"1.0\",null]}");
            history(jdbc, 7, "alpha", "CRITERION", "EDIT", "{}");
            history(jdbc, 8, "alpha", "CRITERION_LINK", "LINK", "{}");
            history(jdbc, 9, "alpha", "CRITERION", "UNLINK", "{\"project_version\":[\"2.0\",null]}");
            assertThat(archive.linkHistory(null)).extracting(CriterionVersionArchiveRepository.LinkHistoryRow::id)
                    .containsExactly(5L, 6L, 9L);
            assertThat(archive.linkHistory("alpha")).containsExactly(
                    new CriterionVersionArchiveRepository.LinkHistoryRow(5, "alpha", "ALPHA-C-1", "LINK",
                            "{\"project_version\":[null,\"2.0\"]}"),
                    new CriterionVersionArchiveRepository.LinkHistoryRow(9, "alpha", "ALPHA-C-1", "UNLINK",
                            "{\"project_version\":[\"2.0\",null]}"));

            insertAudit(jdbc, 1, "CRIT_LINK_DISCARDED");
            jdbc.sql("UPDATE owner_audit SET subject = 'ALPHA-C-1|2.0' WHERE id = 1").update();
            insertAudit(jdbc, 2, "CRIT_LINK_RESTORED");
            jdbc.sql("UPDATE owner_audit SET subject = 'ALPHA-C-1|3.0' WHERE id = 2").update();
            assertThat(archive.audited(OwnerAction.CRIT_LINK_DISCARDED, "ALPHA-C-1|2.0")).isTrue();
            assertThat(archive.audited(OwnerAction.CRIT_LINK_DISCARDED, "ALPHA-C-1|3.0")).isFalse();
            assertThat(archive.audited(OwnerAction.CRIT_LINK_DISCARDED, "alpha-c-1|2.0")).isFalse();
            assertThat(archive.audited(OwnerAction.CRIT_LINK_RESTORED, "ALPHA-C-1|3.0")).isTrue();
        }
    }

    private static void history(JdbcClient jdbc, long id, String project, String entity, String op, String changes) {
        jdbc.sql("INSERT INTO history (id, occurred_at, author_id, login, actor_assurance, entity, entity_id, op, changes, "
                + "reason, operation_key, project_id) VALUES (:id, :at, 'claude:old', 'ledger_author', 'DECLARED', :entity, "
                + "'ALPHA-C-1', :op, :changes, 'a reason of length', :key, :project)")
                .param("id", id).param("at", Timestamp.from(T0)).param("entity", entity).param("op", op)
                .param("changes", changes).param("key", "h-" + id).param("project", project).update();
    }

    /** A 12.x database (schema V31) with criteria linked to versions: the copy the operator restores from a backup. */
    private static void seedTwelve(JdbcClient jdbc) {
        jdbc.sql("""
                INSERT INTO project (id, code, title, display_name, next_issue_no, version, created_by)
                VALUES ('p1', 'P1', 'p1', 'p1', 0, 1, 'user:owner'), ('p2', 'P2', 'p2', 'p2', 0, 1, 'user:owner')
                """).update();
        jdbc.sql("""
                INSERT INTO project_version (project_id, id, name) VALUES
                  ('p1', 'v-1', '1.0'), ('p1', 'v-2', '2.0'), ('p1', 'v-3', '3.0'), ('p1', 'v-3', '3.0-rc'),
                  ('p1', 'v-5', NULL), ('p2', 'w-1', '1.0')
                """).update();
        jdbc.sql("""
                INSERT INTO milestone_criterion (id, id_key, project_id, milestone_name, code, criterion_text, state,
                                                 version, created_by)
                VALUES ('P1-C-1', 'P1-C-1', 'p1', '1.0', 'G1', 'gate', 'UNKNOWN', 1, 'claude:a'),
                       ('P1-C-2', 'P1-C-2', 'p1', '2.0', 'G2', 'gate', 'UNKNOWN', 1, 'claude:a'),
                       ('P2-C-1', 'P2-C-1', 'p2', '9.0', 'G1', 'gate', 'UNKNOWN', 1, 'claude:a')
                """).update();
        jdbc.sql("""
                INSERT INTO project_version_item (project_id, version_id, item_kind, item_id) VALUES
                  ('p1', 'v-2', 'criterion', 'P1-C-1'),
                  ('p1', 'v-1', 'criterion', 'P1-C-1'),
                  ('p1', 'v-3', 'criterion', 'P1-C-2'),
                  ('p1', 'v-2', 'criterion', 'P1-C-2'),
                  ('p1', 'v-404', 'criterion', 'P1-C-1'),
                  ('p1', 'v-5', 'criterion', 'P1-C-1'),
                  ('p1', 'v-2', 'criterion', 'P1-C-404'),
                  ('p1', 'v-2', 'issue', 'P1-I-0001'),
                  ('p2', 'w-1', 'criterion', 'P2-C-1'),
                  ('p2', 'w-1', 'criterion', 'P2-C-1')
                """).update();
    }

    /** The registration of the PostgreSQL driver of the test database. */
    private static DriverRegistration registration() {
        Map<String, Object> driver = TestDriverRegistration.settings();
        return new DriverRegistration(Path.of((String) driver.get("ledger.jdbc.driver.jar")), PostgresDriver.CLASS_NAME,
                (String) driver.get("ledger.jdbc.driver.sha256"), null);
    }

    /** The driver as the context of a program holds it: loaded once, closed by the caller. */
    private static RegisteredDriver loadedDriver() {
        return new DriverLoader().load(registration());
    }

    /** The repository as the context makes it, around the one driver of that context. */
    private static CriterionVersionBackupRepository backupRepository(RegisteredDriver driver) {
        StaticListableBeanFactory beans = new StaticListableBeanFactory();
        beans.addBean("registeredDriver", driver);
        return new CriterionVersionBackupRepository(beans.getBeanProvider(RegisteredDriver.class));
    }

    private static CriterionVersionBackupRepository.Access access(String schema) {
        return access(TestDatabase.shared().settings().url(), schema);
    }

    private static CriterionVersionBackupRepository.Access access(UpgradeSchema schema) {
        return access(schema.url(), schema.name());
    }

    private static CriterionVersionBackupRepository.Access access(String url, String schema) {
        TestDatabase database = TestDatabase.shared();
        return new CriterionVersionBackupRepository.Access(url, database.settings().user(),
                database.settings().ownerPassword().orElseThrow().toCharArray(), schema);
    }

    @Test
    @DisplayName("CVL-05: a copy of a 12.x database (V31) is read over the registered driver: every criterion link to a version that is not the criterion's milestone, one entry per name of the version id, of every project or of one; a link to its own milestone, to a missing version or criterion, to an unnamed version, and a link of another kind are not read; the schema version is reported")
    void aCopyBeforeTheUpgradeIsRead() throws IOException {
        try (UpgradeSchema schema = UpgradeSchema.at(31); RegisteredDriver driver = loadedDriver()) {
            JdbcClient jdbc = JdbcClient.create(schema.dataSource());
            seedTwelve(jdbc);

            CriterionVersionBackupRepository.Read all = backupRepository(driver).read(access(schema), null);
            assertThat(all.schemaVersion()).isEqualTo(31);
            assertThat(all.beforeUpgrade()).isTrue();
            assertThat(all.links()).containsExactly(
                    new BackupLink("p1", "P1-C-1", "v-2", "2.0"),
                    new BackupLink("p1", "P1-C-2", "v-3", "3.0"),
                    new BackupLink("p1", "P1-C-2", "v-3", "3.0-rc"),
                    new BackupLink("p2", "P2-C-1", "w-1", "1.0"));
            assertThat(backupRepository(driver).read(access(schema), "p2").links())
                    .containsExactly(new BackupLink("p2", "P2-C-1", "w-1", "1.0"));
            assertThat(backupRepository(driver).read(access(schema), "p9").links()).isEmpty();
        }
    }

    @Test
    @DisplayName("CVL-06: a copy past the upgrade (V39) is reported with its version and not read; a copy older than the links (V15) and a schema without a ledger report no links; the access never prints its password")
    void aCopyAfterTheUpgradeOrWithoutLinksIsReported() throws IOException {
        try (UpgradeSchema after = UpgradeSchema.at(39); UpgradeSchema old = UpgradeSchema.at(15);
                TestSchema empty = TestDatabase.shared().newSchema(); RegisteredDriver driver = loadedDriver()) {

            CriterionVersionBackupRepository.Read upgraded = backupRepository(driver).read(access(after), null);
            assertThat(upgraded).isEqualTo(new CriterionVersionBackupRepository.Read(39, false, List.of()));
            assertThat(backupRepository(driver).read(access(old), null))
                    .isEqualTo(new CriterionVersionBackupRepository.Read(15, true, List.of()));
            assertThat(backupRepository(driver).read(access(empty.name()), null))
                    .isEqualTo(new CriterionVersionBackupRepository.Read(0, true, List.of()));

            char[] secret = "not-printed-secret".toCharArray();
            CriterionVersionBackupRepository.Access shown = new CriterionVersionBackupRepository.Access(
                    "jdbc:postgresql://h/db?password=inurl", "alice", secret, "s");
            assertThat(shown.toString()).doesNotContain("not-printed-secret", "inurl").contains("alice", "<hidden>");
            assertThat(shown).isEqualTo(new CriterionVersionBackupRepository.Access(
                    "jdbc:postgresql://h/db?password=inurl", "alice", "not-printed-secret".toCharArray(), "s"))
                    .hasSameHashCodeAs(new CriterionVersionBackupRepository.Access(
                            "jdbc:postgresql://h/db?password=inurl", "alice", "other".toCharArray(), "s"))
                    .isNotEqualTo(new CriterionVersionBackupRepository.Access(
                            "jdbc:postgresql://h/db?password=inurl", "alice", "other".toCharArray(), "s"))
                    .isNotEqualTo("Access");
            // each part of the access counts for its equality
            assertThat(shown).isNotEqualTo(new CriterionVersionBackupRepository.Access("jdbc:postgresql://h/other", "alice",
                    "not-printed-secret".toCharArray(), "s"))
                    .isNotEqualTo(new CriterionVersionBackupRepository.Access("jdbc:postgresql://h/db?password=inurl", "bob",
                            "not-printed-secret".toCharArray(), "s"))
                    .isNotEqualTo(new CriterionVersionBackupRepository.Access("jdbc:postgresql://h/db?password=inurl",
                            "alice", "not-printed-secret".toCharArray(), "t"));
        }
    }

    @Test
    @DisplayName("CVL-07: the connection to the copy is read-only: a write in the read is refused by the database and leaves the copy as it was; a wrong password is SCHEMA_DATABASE_UNREACHABLE whose arguments hold neither password; without a registered driver in the context the read is DRIVER_NOT_CONFIGURED; without a schema the connection is read-only as well")
    void theCopyIsReadOnly() throws IOException {
        try (UpgradeSchema schema = UpgradeSchema.at(31); RegisteredDriver driver = loadedDriver()) {
            JdbcClient jdbc = JdbcClient.create(schema.dataSource());
            seedTwelve(jdbc);
            TestDatabase database = TestDatabase.shared();
            char[] password = database.settings().ownerPassword().orElseThrow().toCharArray();

            assertThatThrownBy(() -> BackupConnections.read(driver, schema.url(),
                    database.settings().user(), password, schema.name(), connection -> {
                        try (PreparedStatement write = connection.prepareStatement(
                                "DELETE FROM project_version_item WHERE item_kind = 'criterion'")) {
                            return write.executeUpdate();
                        }
                    })).isInstanceOfSatisfying(InfrastructureException.class, refused -> {
                        assertThat(refused.code()).isEqualTo(InfrastructureCode.SCHEMA_DATABASE_UNREACHABLE);
                        assertThat(((SQLException) refused.getCause()).getSQLState()).isEqualTo("25006");
                    });
            assertThat(jdbc.sql("SELECT COUNT(*) FROM project_version_item WHERE item_kind = 'criterion'")
                    .query(Long.class).single()).isEqualTo(9);

            char[] wrong = "wrong-password-value".toCharArray();
            assertThatThrownBy(() -> backupRepository(driver).read(new CriterionVersionBackupRepository.Access(
                    schema.url(), database.settings().user(), wrong, schema.name()), null))
                    .isInstanceOfSatisfying(InfrastructureException.class, refused -> {
                        assertThat(refused.code()).isEqualTo(InfrastructureCode.SCHEMA_DATABASE_UNREACHABLE);
                        assertThat(String.join(" ", refused.args())).doesNotContain("wrong-password-value")
                                .doesNotContain(String.valueOf(password)).contains(schema.url());
                    });

            StaticListableBeanFactory none = new StaticListableBeanFactory();
            CriterionVersionBackupRepository unwired = new CriterionVersionBackupRepository(
                    none.getBeanProvider(RegisteredDriver.class));
            assertThatThrownBy(() -> unwired.read(access(schema), null))
                    .isInstanceOfSatisfying(InfrastructureException.class,
                            refused -> assertThat(refused.code()).isEqualTo(InfrastructureCode.DRIVER_NOT_CONFIGURED));

            // without a schema the connection keeps the account's own default schema, and it is read-only all the same
            List<Boolean> state = BackupConnections.read(driver, database.settings().url(),
                    database.settings().user(), password, null,
                    connection -> List.of(connection.isReadOnly(), connection.getAutoCommit()));
            assertThat(state)
                    .containsExactly(true, false);
        }
    }

    @Test
    @DisplayName("every read of a copy uses the one driver that the context loaded: while a read runs there is exactly the one private copy of that driver (no read loads the jar again), and after the reads the driver is still open with its copy, until its owner closes it")
    void everyReadUsesTheOneLoadedDriver() throws IOException {
        Path copies = Files.createDirectory(temp.resolve("driver-copies"));
        List<Long> copiesDuringReads = new ArrayList<>();
        try (UpgradeSchema schema = UpgradeSchema.at(15);
                RegisteredDriver driver = DriverLoaders.copyingInto(copies).load(registration())) {
            assertThat(jarsIn(copies)).as("the context loaded the driver once").isEqualTo(1L);
            CriterionVersionBackupRepository repository = backupRepository(driver);
            for (int read = 0; read < 3; read++) {
                BackupConnections.read(driver, schema.url(), TestDatabase.shared().settings().user(),
                        TestDatabase.shared().settings().ownerPassword().orElseThrow().toCharArray(), schema.name(),
                        connection -> copiesDuringReads.add(jarsIn(copies)));
                assertThat(repository.read(access(schema), null).schemaVersion()).isEqualTo(15);
            }
            assertThat(copiesDuringReads).containsExactly(1L, 1L, 1L);
            assertThat(jarsIn(copies)).as("the reads left the driver of the context open").isEqualTo(1L);
        }
        assertThat(jarsIn(copies)).as("closing the driver removed its copy").isZero();
    }

    private static long jarsIn(Path directory) {
        try (java.util.stream.Stream<Path> files = Files.list(directory)) {
            return files.filter(file -> file.getFileName().toString().endsWith(".jar")).count();
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    private static void grantExisting(JdbcClient jdbc, String account) throws IOException {
        String template = new ClassPathResource(GrantApplier.TEMPLATE, CriterionVersionArchiveTest.class.getClassLoader())
                .getContentAsString(StandardCharsets.UTF_8);
        java.util.Set<String> existing = java.util.Set.copyOf(jdbc.sql("SELECT table_name FROM information_schema.tables "
                + "WHERE table_schema = current_schema()").query(String.class).list());
        java.util.regex.Pattern onTable = java.util.regex.Pattern.compile(" ON (\\w+) TO ");
        template.lines().filter(line -> line.startsWith("GRANT ")).filter(line -> {
            java.util.regex.Matcher table = onTable.matcher(line);
            return table.find() && existing.contains(table.group(1));
        }).map(line -> line.replace("${dml_account}", account).replace(";", ""))
                .forEach(statement -> jdbc.sql(statement).update());
    }

    private static List<String> rows(JdbcClient jdbc, String sql) {
        return jdbc.sql(sql).query((rs, n) -> {
            List<String> values = new ArrayList<>();
            for (int column = 1; column <= rs.getMetaData().getColumnCount(); column++) {
                values.add(rs.getString(column));
            }
            return String.join(",", values);
        }).list();
    }

    private static Map<String, TreeSet<String>> rights(JdbcClient owner, String schema, String account) {
        Map<String, TreeSet<String>> rights = new TreeMap<>();
        owner.sql("SELECT table_name, privilege_type FROM information_schema.role_table_grants "
                + "WHERE table_schema = :schema AND grantee = :account")
                .param("schema", schema).param("account", account)
                .query((rs, n) -> rights.computeIfAbsent(rs.getString(1), table -> new TreeSet<>())
                        .add(rs.getString(2)))
                .list();
        return rights;
    }
}
