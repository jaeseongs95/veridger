// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.database.schema.SchemaMigrator;
import org.veridger.database.schema.SchemaProperties;
import org.veridger.database.support.Databases;
import org.veridger.database.support.LedgerDatabaseExtension;
import org.veridger.database.support.Parallel;
import org.veridger.database.support.SchemaFiles;
import org.veridger.database.time.UtcTime;
import org.veridger.testplatform.database.ClonedDatabase;
import org.veridger.testplatform.database.TestSql;

/**
 * The upgrade over V62 on a database with history: the rows get the owner, the project and the milestones that they had when they
 * were written, and what the ledger did not record stays empty.
 */
@VeridgerKind("INT")
@ExtendWith(LedgerDatabaseExtension.class)
class HistoryMilestonesMigrationTest {

    private static final int BEFORE = 61;
    private static final Instant T0 = Instant.parse("2026-12-21T00:00:00Z");
    private static final String NOTHING = "{}";
    private static final String ISSUE = "PA-I-1";

    private DataSource owner;
    private JdbcClient jdbc;
    private SchemaMigrator migrator;
    private long lastId;

    @BeforeEach
    void aLedgerBeforeTheFile(Databases databases) {
        ClonedDatabase copy = databases.newDatabaseAt(BEFORE);
        owner = Databases.tablesOf(copy);
        jdbc = TestSql.client(owner);
        String schema = jdbc.sql("SELECT current_schema()").query(String.class).single();
        migrator = SchemaFiles.migrator(owner, schema, SchemaProperties.DEFAULT_LOCATION, T0);
        for (String project : List.of("a", "b")) {
            jdbc.sql("INSERT INTO project (id, code, title, version, created_by) VALUES (:id, :code, 'Project', 1, 'user:owner')")
                    .param("id", project).param("code", "P" + project.toUpperCase(Locale.ROOT)).update();
        }
    }

    /** A history row; its number is its place in the history and its time is as many seconds after {@code T0}. */
    @RequiredArgsConstructor(access = AccessLevel.PRIVATE)
    private final class Row {

        private final String entity;
        private final String entityId;
        private final String op;
        private String changes = NOTHING;
        private @Nullable String before;
        private @Nullable String owner;
        private @Nullable String project = "a";
        private @Nullable String operation;
        private @Nullable Long corrects;

        private Row changes(String value) {
            changes = value;
            return this;
        }

        private Row before(String value) {
            before = value;
            return this;
        }

        private Row owner(String value) {
            owner = value;
            return this;
        }

        private Row withoutProject() {
            project = null;
            return this;
        }

        private Row ofOneOperation() {
            operation = "save";
            return this;
        }

        private Row corrects(long id) {
            corrects = id;
            return this;
        }

        private long write() {
            long id = ++lastId;
            jdbc.sql("INSERT INTO history (id, occurred_at, author_id, login, actor_assurance, entity, entity_id, op, changes, "
                    + "before_data, reason, corrects_id, operation_key, owner_key, project_id) VALUES (:id, :at, 'claude:a', 'author', "
                    + "'DECLARED', :entity, :entityId, :op, :changes, :before, 'an old row', :corrects, :operation, :owner, :project)")
                    .param("id", id).param("at", UtcTime.toDb(at(id))).param("entity", entity).param("entityId", entityId)
                    .param("op", op).param("changes", changes).param("before", before).param("corrects", corrects)
                    .param("operation", operation == null ? "operation-" + id : operation).param("owner", owner)
                    .param("project", project).update();
            return id;
        }
    }

    private static Instant at(long id) {
        return T0.plusSeconds(id);
    }

    private Row row(String entity, String entityId, String op) {
        return new Row(entity, entityId, op);
    }

    private long edit(String entity, String entityId) {
        return row(entity, entityId, "EDIT").write();
    }

    private long link(String milestone) {
        return row("ISSUE", ISSUE, "LINK").changes("{\"milestone\":[null,\"" + milestone + "\"]}").write();
    }

    private long unlink(String milestone) {
        return row("ISSUE", ISSUE, "UNLINK").changes("{\"milestone\":[\"" + milestone + "\",null]}").write();
    }

    private void milestone(String id, String nameNow, int place) {
        jdbc.sql("INSERT INTO milestone (id, project_id, name, sort_order, status) VALUES (:id, 'a', :name, :place, 'ACTIVE')")
                .param("id", id).param("name", nameNow).param("place", place).update();
    }

    private void linkedNow(String issue, String milestone) {
        jdbc.sql("INSERT INTO milestone_item (project_id, milestone_id, item_kind, item_id) VALUES ('a', :milestone, 'issue', :id)")
                .param("milestone", milestone).param("id", issue).update();
    }

    private void issue(String id) {
        jdbc.sql("INSERT INTO issue (id, project_id, title, category, severity, status, version, created_at, updated_at, created_by) "
                + "VALUES (:id, 'a', 'Issue', 'BUG', 'P2', 'OPEN', 1, :at, :at, 'claude:a')")
                .param("id", id).param("at", UtcTime.toDb(T0)).update();
    }

    private void spec(String id, String project) {
        jdbc.sql("INSERT INTO spec (id, id_key, project_id, title, status, version, created_at, updated_at, created_by) "
                + "VALUES (:id, :id, :project, 'Spec', 'PLANNED', 1, :at, :at, 'claude:a')")
                .param("id", id).param("project", project).param("at", UtcTime.toDb(T0)).update();
    }

    private void task() {
        jdbc.sql("INSERT INTO task (id, id_key, project_id, title, state, version, created_at, updated_at, created_by) "
                + "VALUES ('T', 'T', 'a', 'Task', 'PLANNED', 1, :at, :at, 'claude:a')")
                .param("at", UtcTime.toDb(T0)).update();
    }

    private String ownerAndProject(long id) {
        return jdbc.sql("SELECT COALESCE(owner_key, '-') || ' ' || COALESCE(project_id, '-') FROM history WHERE id = :id")
                .param("id", id).query(String.class).single();
    }

    /** The names of the milestones of every row that has one, by the number of the row. */
    private Map<Long, List<String>> milestones() {
        Map<Long, List<String>> found = new TreeMap<>();
        jdbc.sql("SELECT hm.history_id, hm.milestone_name FROM history_milestone hm JOIN history h ON h.id = hm.history_id "
                + "AND h.occurred_at = hm.occurred_at AND h.project_id = hm.project_id ORDER BY hm.history_id, hm.milestone_name")
                .query(rs -> {
                    found.computeIfAbsent(rs.getLong(1), _ -> new ArrayList<>()).add(rs.getString(2));
                });
        return found;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9853")
    @Test
    @DisplayName("a row without an owner or a project gets the ones that it or the row it corrects recorded, and a key that two records could own stays without")
    void theOwnersAndProjects() {
        issue(ISSUE);
        spec("S", "a");
        spec("S|X", "b");
        task();
        long issue = row("ISSUE", "PA-I-1", "CREATE").withoutProject().write();
        long gone = row("ISSUE", "PA-I-9", "CREATE").withoutProject().write();
        long observed = row("ISSUE_CASE", "PA-I-1|1", "CREATE").owner("PA-I-1").withoutProject().write();
        long ambiguous = row("SPEC_TASK", "S|X|T", "LINK").withoutProject().write();
        long recorded = row("SPEC_TASK", "S|X|T", "UNLINK").before("{\"spec_id\":\"S\",\"task_id\":\"X|T\"}").withoutProject().write();
        long delivered = row("DELIVERABLE", "spec:S|X@CODE_PATCH:r", "CREATE").changes("{\"target_id\":[null,\"S|X\"]}")
                .withoutProject().write();
        long amended = row("DELIVERABLE", "spec:S|X@CODE_PATCH:r", "EDIT").before("{\"target_id\":\"S|X\"}").withoutProject().write();
        long corrected = row("DELIVERABLE", "spec:S|X@CODE_PATCH:r", "CORRECT").corrects(delivered).withoutProject().write();
        long unknown = row("DELIVERABLE", "task:T@CODE_PATCH:r", "EDIT").withoutProject().write();
        long bare = row("DELIVERABLE", "PA-I-1@abc", "CREATE").owner("PA-I-1").withoutProject().write();

        assertThat(migrator.migrate()).startsWith(62);

        assertThat(ownerAndProject(issue)).isEqualTo("- a");
        assertThat(ownerAndProject(gone)).isEqualTo("- -");
        assertThat(ownerAndProject(observed)).isEqualTo("PA-I-1 a");
        assertThat(ownerAndProject(ambiguous)).isEqualTo("- -");
        assertThat(ownerAndProject(recorded)).isEqualTo("S a");
        assertThat(ownerAndProject(delivered)).isEqualTo("S|X b");
        assertThat(ownerAndProject(amended)).isEqualTo("S|X b");
        assertThat(ownerAndProject(corrected)).isEqualTo("S|X b");
        assertThat(ownerAndProject(unknown)).as("it names its task in the key alone").isEqualTo("- -");
        assertThat(ownerAndProject(bare)).isEqualTo("PA-I-1 a");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9854")
    @Test
    @DisplayName("a row has the milestones that its record was linked to at that time, by the names of that time, and so have the rows of its cases and links")
    void theMilestonesOfThatTime() {
        issue(ISSUE);
        task();
        milestone("m1", "1.0", 1);
        milestone("m2", "two", 2);
        linkedNow(ISSUE, "m2");
        long created = row("MILESTONE", "m2", "CREATE").changes("{\"name\":[null,\"2.0\"]}").write();
        edit("ISSUE", ISSUE);
        long first = link("1.0");
        long second = link("2.0");
        long observed = row("ISSUE_CASE", "PA-I-1|1", "CREATE").owner("PA-I-1").write();
        long renamed = row("MILESTONE", "m2", "EDIT").changes("{\"name\":[\"2.0\",\"two\"]}").write();
        long both = row("ISSUE_TASK", "PA-I-1|T", "LINK").owner("PA-I-1").write();
        edit("TASK", "T");
        long left = unlink("1.0");
        long last = edit("ISSUE", ISSUE);

        migrator.migrate();

        assertThat(milestones()).isEqualTo(Map.of(created, List.of("2.0"), first, List.of("1.0"), second, List.of("1.0", "2.0"),
                observed, List.of("1.0", "2.0"), renamed, List.of("two"), both, List.of("1.0", "two"), left, List.of("1.0", "two"),
                last, List.of("two")));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9855")
    @Test
    @DisplayName("the rows of the write that created a record in a milestone are of it from the first, and a name that the owner's audit alone changed is followed")
    void theOperationAndTheAuditedRename() {
        issue(ISSUE);
        milestone("m1", "one", 1);
        linkedNow(ISSUE, "m1");
        long create = row("ISSUE", ISSUE, "CREATE").ofOneOperation().write();
        long link = row("ISSUE", ISSUE, "LINK").ofOneOperation().changes("{\"milestone\":[null,\"1.0\"]}").write();
        jdbc.sql("INSERT INTO owner_audit (id, occurred_at, actor, operation, subject, detail) VALUES (1, :at, 'owner', "
                + "'MILESTONE_RENAMED', 'a', 'milestone_id=m1 old_name=\"1.0\" new_name=\"one\"')")
                .param("at", UtcTime.toDb(at(link).plusMillis(500))).update();
        long later = edit("ISSUE", ISSUE);

        migrator.migrate();

        assertThat(milestones()).isEqualTo(Map.of(create, List.of("1.0"), link, List.of("1.0"), later, List.of("one")));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10303")
    @Test
    @DisplayName("a rename of the owner's audit whose detail can be read in two ways is not guessed: the rows have the name that the milestone has now")
    void anAmbiguousAuditedRenameIsNotGuessed() {
        milestone("m1", "c", 1);
        long earlier = edit("MILESTONE", "m1");
        jdbc.sql("INSERT INTO owner_audit (id, occurred_at, actor, operation, subject, detail) VALUES (1, :at, 'owner', "
                + "'MILESTONE_RENAMED', 'a', 'milestone_id=m1 old_name=\"a\" new_name=\"b\" new_name=\"c\"')")
                .param("at", UtcTime.toDb(at(earlier).plusMillis(500))).update();
        long later = edit("MILESTONE", "m1");

        migrator.migrate();

        assertThat(milestones()).isEqualTo(Map.of(earlier, List.of("c"), later, List.of("c")));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9856")
    @Test
    @DisplayName("a link whose end or start the history does not tell is of the rows that name it alone, and a name that no milestone had is of none")
    void whatIsNotRecordedIsNotGuessed() {
        issue(ISSUE);
        issue("PA-I-2");
        milestone("m1", "1.0", 1);
        milestone("m2", "2.0", 2);
        linkedNow("PA-I-2", "m2");
        long started = link("1.0");
        edit("ISSUE", ISSUE);
        long ended = unlink("2.0");
        link("9.9");
        edit("ISSUE", "PA-I-2");

        migrator.migrate();

        assertThat(milestones()).isEqualTo(Map.of(started, List.of("1.0"), ended, List.of("2.0")));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9857")
    @Test
    @DisplayName("a row that another transaction has not committed when the upgrade starts is waited for and gets its milestones")
    void aRowWrittenWhileTheUpgradeStarts() throws Exception {
        issue(ISSUE);
        milestone("m1", "1.0", 1);
        Future<List<Integer>> upgrade = new TransactionTemplate(new DataSourceTransactionManager(owner)).execute(_ -> {
            linkedNow(ISSUE, "m1");
            link("1.0");
            return Parallel.startBehind(jdbc, migrator::migrate);
        });

        assertThat(upgrade.get(60, TimeUnit.SECONDS)).startsWith(62);
        assertThat(milestones()).isEqualTo(Map.of(lastId, List.of("1.0")));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9858")
    @Test
    @DisplayName("the rows of a verification record have the milestones that its targets were linked to at that time, and one whose targets are not known has none")
    void theRowsOfVerifications() {
        issue(ISSUE);
        spec("S", "a");
        task();
        milestone("m1", "1.0", 1);
        milestone("m2", "2.0", 2);
        linkedNow(ISSUE, "m2");
        jdbc.sql("INSERT INTO milestone_item (project_id, milestone_id, item_kind, item_id) VALUES ('a', 'm1', 'task', 'T'), "
                + "('a', 'm1', 'spec', 'S')").update();
        verification("PA-V-1", "issue_id", ISSUE);
        target("PA-V-1", "task_id", "T");
        verification("PA-V-2", "spec_id", "S");
        long none = row("VERIFICATION", "PA-V-1", "CREATE").owner("PA-V-1").write();
        row("TASK", "T", "LINK").changes("{\"milestone\":[null,\"1.0\"]}").write();
        link("2.0");
        long recorded = row("VERIFICATION", "PA-V-2", "CREATE").owner("PA-V-2").write();
        row("SPEC", "S", "LINK").changes("{\"milestone\":[null,\"1.0\"]}").write();
        long retracted = row("VERIFICATION", "PA-V-1", "CORRECT").owner("PA-V-1").corrects(none).write();
        long unknown = row("VERIFICATION", "PA-V-9", "CREATE").owner("PA-V-9").write();
        long later = row("VERIFICATION", "PA-V-2", "CORRECT").owner("PA-V-2").corrects(recorded).write();

        migrator.migrate();

        assertThat(milestones()).doesNotContainKeys(none, recorded, unknown)
                .containsEntry(retracted, List.of("1.0", "2.0")).containsEntry(later, List.of("1.0"));
    }

    private void verification(String id, String targetColumn, String targetId) {
        jdbc.sql("INSERT INTO verification (id, project_id, ver_no, verdict, method_summary, performed_at, recorded_at, created_by) "
                + "VALUES (:id, 'a', :no, 'PASS', 'read', :at, :at, 'claude:a')").param("id", id)
                .param("no", Long.parseLong(id.substring(id.lastIndexOf('-') + 1))).param("at", UtcTime.toDb(T0)).update();
        target(id, targetColumn, targetId);
    }

    private void target(String verification, String column, String id) {
        jdbc.sql("INSERT INTO verification_target (link_key, verification_id, " + column + ") VALUES (:key, :verification, :target)")
                .param("key", verification + "|" + id).param("verification", verification).param("target", id).update();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9941")
    @Test
    @DisplayName("a row of a run, of a waiver and of a case link is of that one milestone, another row of a case of all it is linked to")
    void theRowsOfTests() {
        milestone("m1", "1.0", 1);
        milestone("m2", "2.0", 2);
        jdbc.sql("INSERT INTO test_case (id, project_id, kind_code, kind_seq, case_no, title, purpose, test_ref_key, state, version, "
                + "created_by, created_at, updated_by, updated_at) VALUES ('PA-UNIT-0001', 'a', 'UNIT', 1, 1, 'Case', 'why', 'manual', "
                + "'ACTIVE', 1, 'claude:a', :at, 'claude:a', :at)").param("at", UtcTime.toDb(T0)).update();
        long case1 = row("TEST_CASE", "PA-UNIT-0001", "CREATE").owner("PA-UNIT-0001").write();
        long link1 = row("TEST_CASE", "PA-UNIT-0001", "LINK").owner("m1").changes("{\"milestone\":[null,\"1.0\"]}").write();
        long link2 = row("TEST_CASE", "PA-UNIT-0001", "LINK").owner("m2").changes("{\"milestone\":[null,\"2.0\"]}").write();
        for (Map.Entry<String, Long> link : Map.of("m1", link1, "m2", link2).entrySet()) {
            jdbc.sql("INSERT INTO test_case_milestone (project_id, case_id, milestone_id, disabled_flag, linked_seq, linked_by, "
                    + "linked_at) VALUES ('a', 'PA-UNIT-0001', :milestone, 0, 0, 'claude:a', :at)")
                    .param("milestone", link.getKey()).param("at", UtcTime.toDb(at(link.getValue()))).update();
        }
        jdbc.sql("INSERT INTO test_run (id, project_id, milestone_id, run_no, run_key, params_sha256, source, expected_shards, state, "
                + "pass_count, fail_count, error_count, skip_count, flaky_count, created_by, created_at, version) VALUES ('PA-TR-0001', "
                + "'a', 'm2', 1, 'k', :hash, 'LOCAL', 1, 'OPEN', 0, 0, 0, 0, 0, 'claude:a', :at, 1)")
                .param("hash", "c".repeat(64)).param("at", UtcTime.toDb(T0)).update();
        long run = row("TEST_RUN", "PA-TR-0001", "CREATE").owner("PA-TR-0001").write();
        long edited = row("TEST_CASE", "PA-UNIT-0001", "EDIT").owner("PA-UNIT-0001").write();
        long plan = row("TEST_PLAN", "PA-TP-0001", "CREATE").owner("PA-TP-0001").changes("{\"milestone\":[null,\"2.0\"]}").write();
        long published = row("TEST_PLAN", "PA-TP-0001", "EDIT").owner("PA-TP-0001").write();
        row("TEST_PLAN", "PA-TP-0002", "CREATE").owner("PA-TP-0002").changes("{\"milestone\":[null,\"9.9\"]}").write();
        long synced = row("TEST_PLAN", "m1", "EDIT").owner("m1").write();

        migrator.migrate();

        assertThat(milestones()).doesNotContainKey(case1).isEqualTo(Map.of(link1, List.of("1.0"), link2, List.of("2.0"),
                run, List.of("2.0"), edited, List.of("1.0", "2.0"), plan, List.of("2.0"), published, List.of("2.0"),
                synced, List.of("1.0")));
    }
}
