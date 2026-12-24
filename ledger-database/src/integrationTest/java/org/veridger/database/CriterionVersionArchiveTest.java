// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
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
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.database.repository.CriterionVersionArchiveRepository;
import org.veridger.database.repository.CriterionVersionArchiveRepository.Archived;
import org.veridger.database.repository.CriterionVersionArchiveRepository.SourceKind;
import org.veridger.database.schema.SchemaMigrator;
import org.veridger.database.schema.SchemaProperties;
import org.veridger.database.support.Databases;
import org.veridger.database.support.QueryRows;
import org.veridger.database.support.SchemaFiles;
import org.veridger.domain.rule.OwnerAction;
import org.veridger.database.support.UpgradeSchema;
import org.veridger.database.support.LedgerDatabaseExtension;
import org.veridger.testing.database.TestDatabase;
import org.veridger.testing.database.TestSchemaServices;

/**
 * CVL-01 to CVL-04 and V60 checks: the read-only archive of the 12.x links of a release criterion to another version (V39) and
 * the history reads that fill it, on the PostgreSQL of the test PC, each case in schemas of its own: the upgrade of a V38
 * database keeps its rows and makes the shared audit CHECK take the two new operations, the table keeps its own rules, the
 * application account may only read it, and the archive repository reads and writes what it is given (including {@code history}
 * {@code LINK}/{@code UNLINK} rows and {@code criterion_version_link} on V60).
 */
@VeridgerKind("INT")
@ExtendWith(LedgerDatabaseExtension.class)
class CriterionVersionArchiveTest {

    private static final Instant T0 = Instant.parse("2026-12-07T10:00:00Z");

    @TempDir
    Path temp;

    private Path shippedFilesUpTo(int version) {
        return SchemaFiles.shippedUpTo(temp.resolve("up-to-" + version), version);
    }

    private static SchemaMigrator migrator(DataSource owner, String schema, Path files) {
        return TestSchemaServices.migrator(owner, new SchemaProperties(files.toUri().toString(), true, schema),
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
            String source, @Nullable Long history) {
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

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0435")
    @Test
    @DisplayName("CVL-01: a V38 database with projects, milestones, a criterion and audit rows migrates to V39 with every row unchanged and an empty archive; the audit CHECK written again takes every earlier operation and the two new ones (CRIT_LINK_RESTORED, CRIT_LINK_DISCARDED) and refuses an unknown one")
    void anEarlierDatabaseMigratesAndTheAuditCheckTakesTheNewOperations() {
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

            assertThat(migrator(owner, schema.name(), shippedFilesUpTo(39)).migrate()).containsExactly(39);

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

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0431")
    @Test
    @DisplayName("CVL-02: the archive keeps its rules by itself: one row per project, criterion and version name; the criterion, the project and a milestone of that same project must exist; the source is BACKUP (no history row) or HISTORY_KEEP / HISTORY (with one); the version name is not empty")
    void theArchiveKeepsItsRules() {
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

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0434")
    @Test
    @DisplayName("CVL-03: after the upgrade of a granted V38 database the application account has no right on the archive until the grant step runs; then it has SELECT on it and nothing else (it cannot insert, change or delete a row), and its rights on every earlier table are those it had before")
    void theApplicationAccountMayOnlyReadTheArchive() {
        TestDatabase database = TestDatabase.shared();
        String account = database.settings().appUser();
        try (UpgradeSchema schema = UpgradeSchema.at(38)) {
            // the grants of an installation before this file: the lines of the template for the tables that V38 has
            Map<String, TreeSet<String>> before = QueryRows.grantAsInstalled(schema, account, _ -> true);
            assertThat(before).containsKey("milestone_criterion").doesNotContainKey("criterion_version_link");
            DataSource owner = schema.dataSource();
            JdbcClient jdbc = JdbcClient.create(owner);

            QueryRows.assertGrantsNothing(() -> migrator(owner, schema.name(), shippedFilesUpTo(39)).migrate(), jdbc, schema.name(),
                    account, before);

            // the grant template is that of the latest schema, which the operator's step runs after every file is applied
            migrator(owner, schema.name(), shippedFilesUpTo(Integer.MAX_VALUE)).migrate();
            TestSchemaServices.grants(owner).apply(account);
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

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0433")
    @Test
    @DisplayName("CVL-04: the archive repository inserts a row with every value, reads it back by project and by criterion, tells whether a row of a key exists (case of the name included), and reads the criterion LINK / UNLINK history rows in order, of one project or of all; audited() finds an audit row only of its operation and exact subject")
    void theArchiveRepositoryReadsAndWritesWhatItIsGiven() {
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

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9531")
    @Test
    @DisplayName("V60: archive repository inserts HISTORY, HISTORY_KEEP, and existing BACKUP rows, queries archivedOf including empty input, reads CRITERION LINK/UNLINK history, and checks auditedSubjects")
    void v60HistoryLinksAndArchiveOperations(Databases databases) {
        DataSource owner = Databases.tablesOf(databases.newDatabase());
        JdbcClient jdbc = JdbcClient.create(owner);
        seedLedger(jdbc);
        CriterionVersionArchiveRepository archive = new CriterionVersionArchiveRepository(jdbc);
        Archived fromHistory = new Archived("alpha", "ALPHA-C-1", "1.5", null, "v-2", SourceKind.HISTORY, 10L,
                T0, "cli:carol");
        Archived fromKeep = new Archived("alpha", "ALPHA-C-1", "2.0", "v-2", "v-2", SourceKind.HISTORY_KEEP, 11L,
                T0.plusNanos(1_000), "cli:alice");
        Archived existingBackup = new Archived("alpha", "ALPHA-C-1", "2.5", null, "v-2", SourceKind.BACKUP, null,
                T0.plusNanos(2_000), "cli:bob");
        archive.insert(fromHistory);
        archive.insert(fromKeep);
        archive.insert(existingBackup);

        assertThat(archive.archived("alpha")).containsExactly(fromHistory, fromKeep, existingBackup);
        assertThat(archive.archivedOf(List.of())).isEmpty();
        assertThat(archive.archivedOf(List.of("ALPHA-C-1"))).containsEntry("ALPHA-C-1",
                List.of(fromHistory, fromKeep, existingBackup));

        history(jdbc, 10, "alpha", "CRITERION", "LINK", "{\"project_version\":[null,\"1.5\"]}");
        history(jdbc, 11, "alpha", "CRITERION", "UNLINK", "{\"project_version\":[\"1.5\",null]}");
        history(jdbc, 12, "beta", "CRITERION", "LINK", "{\"project_version\":[null,\"1.0\"]}");
        assertThat(archive.linkHistory("alpha")).extracting(CriterionVersionArchiveRepository.LinkHistoryRow::id)
                .containsExactly(10L, 11L);
        assertThat(archive.linkHistory(null)).extracting(CriterionVersionArchiveRepository.LinkHistoryRow::id)
                .containsExactly(10L, 11L, 12L);

        insertAudit(jdbc, 20, "CRIT_LINK_RESTORED");
        jdbc.sql("UPDATE owner_audit SET subject = 'ALPHA-C-1|1.5' WHERE id = 20").update();
        assertThat(archive.auditedSubjects(OwnerAction.CRIT_LINK_RESTORED, null)).isEmpty();
        assertThat(archive.auditedSubjects(OwnerAction.CRIT_LINK_RESTORED, List.of())).isEmpty();
        assertThat(archive.auditedSubjects(OwnerAction.CRIT_LINK_RESTORED,
                List.of("ALPHA-C-1|1.5", "alpha-c-1|1.5", "ALPHA-C-1|9.9")))
                .containsExactly("ALPHA-C-1|1.5");
    }

    private static List<String> rows(JdbcClient jdbc, String sql) {
        return QueryRows.rows(jdbc.sql(sql), ",");
    }

    private static Map<String, TreeSet<String>> rights(JdbcClient owner, String schema, String account) {
        return QueryRows.rights(owner, schema, account);
    }
}
