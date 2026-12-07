// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.sql.DataSource;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.veridger.database.schema.GrantApplier;
import org.veridger.database.schema.MigrationFile;
import org.veridger.database.schema.SchemaMigrator;
import org.veridger.database.schema.SchemaProperties;
import org.veridger.database.support.LedgerDatabaseExtension;
import org.veridger.database.support.TestClock;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;
import org.veridger.testing.database.TestDatabase;
import org.veridger.testing.database.TestSchema;
import org.veridger.testing.database.TestSchemaServices;

/**
 * The upgrade of a 14.2 database (schema V35) by V36 on the PostgreSQL of the test PC, one schema per test: the milestones get
 * distinct temporary sort orders of zero or below that the unique key then guards, the release criteria are made again without
 * their copy of the milestone name and keep every other column and their milestone, the history is not touched and accepts
 * the milestone kind, and rows V36 could not carry stop the run before it starts. The application account loses its grants on
 * the table made again, which the start check names until the grants are applied again.
 */
@ExtendWith(LedgerDatabaseExtension.class)
class MilestoneOrderMigrationTest {

    private static final Instant T0 = Instant.parse("2026-12-07T09:00:00Z");
    private static final String V36_FILE = "V36__milestone_order_and_criterion_keys.sql";

    @TempDir
    Path temp;

    private int directories;

    /** A directory with the shipped schema files up to {@code last}. */
    private Path filesUpTo(int last) {
        try {
            Path dir = Files.createDirectories(temp.resolve("d" + directories++));
            for (MigrationFile file : MigrationFile.load(new PathMatchingResourcePatternResolver(),
                    SchemaProperties.DEFAULT_LOCATION)) {
                if (file.version() <= last) {
                    Files.writeString(dir.resolve(file.fileName()), file.text(), StandardCharsets.UTF_8);
                }
            }
            return dir;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static SchemaProperties properties(Path dir, String schema) {
        return new SchemaProperties(dir.toUri().toString(), true, schema);
    }

    private SchemaMigrator upTo(DataSource pool, String schema, int last) {
        return TestSchemaServices.migrator(pool, properties(filesUpTo(last), schema), new TestClock(T0));
    }

    /**
     * The grants a 14.2 installation holds: the statements of the grant template of this build on the tables a V35 schema
     * has (the template also names the tables of the later files, which do not exist yet).
     */
    private static void grantAsBefore(JdbcClient owner, String account) {
        String template;
        try {
            template = new ClassPathResource(GrantApplier.TEMPLATE, MilestoneOrderMigrationTest.class.getClassLoader())
                    .getContentAsString(StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        Pattern grant = Pattern.compile("GRANT [A-Z, ]+ ON ([a-z_]+) TO .*");
        template.lines().map(grant::matcher).filter(Matcher::matches)
                .filter(statement -> owner.sql("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = "
                        + "current_schema() AND table_name = :table").param("table", statement.group(1))
                        .query(Long.class).single() == 1)
                .map(statement -> statement.group().replace("${dml_account}", account).replace(";", ""))
                .forEach(statement -> owner.sql(statement).update());
    }

    /** A 14.2 ledger: two projects, milestones of every kind of id, criteria (one of a renamed milestone), history, receipts. */
    private static void populate14(JdbcClient jdbc) {
        for (String project : List.of("p1", "p2")) {
            jdbc.sql("""
                    INSERT INTO project (id, code, title, display_name, next_issue_no, version, created_by)
                    VALUES (:id, :code, :id, :id, 0, 1, 'user:owner')
                    """).param("id", project).param("code", project.toUpperCase(java.util.Locale.ROOT)).update();
        }
        jdbc.sql("""
                INSERT INTO milestone (id, project_id, name, description, status) VALUES
                  ('7b0c2f5e-0000-4000-8000-000000000002', 'p1', '2.0', 'second', 'ACTIVE'),
                  ('1a9d3c11-0000-4000-8000-000000000001', 'p1', 'renamed', NULL, 'CLOSED'),
                  ('ms:p1:1.0', 'p1', '1.0', NULL, 'ARCHIVED'),
                  ('msc:p1:x', 'p1', 'x', NULL, 'ACTIVE'),
                  ('ms:p2:1.0', 'p2', '1.0', NULL, 'ACTIVE')
                """).update();
        jdbc.sql("""
                INSERT INTO milestone_criterion (id, id_key, project_id, milestone_name, goal_label, code, criterion_text,
                                                 state, version, created_by, milestone_id) VALUES
                  ('P1-C-1', 'P1-C-1', 'p1', '1.0', 'goal', 'G-1', 'gate one', 'MET', 3, 'claude:a', 'ms:p1:1.0'),
                  ('P1-C-2', 'P1-C-2', 'p1', 'renamed', NULL, 'G-1', NULL, 'UNKNOWN', 1, 'claude:b',
                   '1a9d3c11-0000-4000-8000-000000000001'),
                  ('P2-C-1', 'P2-C-1', 'p2', '1.0', NULL, 'G-1', 'other project', 'NOT_MET', 2, 'claude:a', 'ms:p2:1.0')
                """).update();
        jdbc.sql("INSERT INTO task (id, id_key, project_id, title, state, version, created_at, updated_at, created_by) "
                + "VALUES ('P1-T-1', 'P1-T-1', 'p1', 't', 'PLANNED', 1, TIMESTAMP '2026-01-01 09:00:00', "
                + "TIMESTAMP '2026-01-01 09:00:00', 'claude:a')").update();
        jdbc.sql("""
                INSERT INTO criterion_link (link_key, criterion_id, task_id, created_by)
                VALUES ('P1-C-1|task|P1-T-1', 'P1-C-1', 'P1-T-1', 'claude:a')
                """).update();
        jdbc.sql("""
                INSERT INTO history (id, occurred_at, author_id, login, actor_assurance, entity, entity_id, op, changes,
                                     reason, operation_key, project_id) VALUES
                  (1, TIMESTAMP '2026-01-01 10:00:00', 'claude:a', 'ledger_author', 'DECLARED', 'CRITERION', 'P1-C-1',
                   'CREATE', '{"milestone":[null,"1.0"]}', 'seed', 'k1', 'p1'),
                  (2, TIMESTAMP '2026-01-02 10:00:00', 'claude:a', 'ledger_author', 'DECLARED', 'ISSUE', 'P1-I-0001',
                   'LINK', '{"milestone":[null,"2.0"]}', 'seed', 'k2', 'p1')
                """).update();
        jdbc.sql("""
                INSERT INTO request_receipt (operation_key, operation, payload_sha256, author_id, login, response, created_at)
                VALUES ('r1', 'BATCH', 'aa', 'claude:a', 'ledger_author',
                        '{"project_id":"p1","milestone_id":"7b0c2f5e-0000-4000-8000-000000000002","name":"2.0","created":true}',
                        TIMESTAMP '2026-01-03 10:00:00')
                """).update();
    }

    private static List<String> rows(JdbcClient jdbc, String sql) {
        return jdbc.sql(sql).query((rs, n) -> {
            StringBuilder row = new StringBuilder();
            for (int c = 1; c <= rs.getMetaData().getColumnCount(); c++) {
                row.append(c == 1 ? "" : "|").append(rs.getString(c));
            }
            return row.toString();
        }).list();
    }

    private static boolean columnExists(JdbcClient jdbc, String schema, String table, String column) {
        return jdbc.sql("SELECT COUNT(*) FROM information_schema.columns WHERE table_schema = :s AND table_name = :t "
                + "AND column_name = :c").param("s", schema).param("t", table).param("c", column)
                .query(Long.class).single() > 0;
    }

    private static void assertClass23(org.assertj.core.api.ThrowableAssert.ThrowingCallable call) {
        Throwable thrown = catchThrowable(call);
        assertThat(thrown).isInstanceOf(DataIntegrityViolationException.class);
        assertThat(((SQLException) NestedExceptionUtils.getMostSpecificCause(thrown)).getSQLState()).startsWith("23");
    }

    @Test
    @DisplayName("MSO-01: V36 on a populated 14.2 ledger gives every milestone a distinct sort order of zero or below per project, keeps every criterion with its columns and milestone (also of a renamed milestone) without the name copy, keeps criterion links and history rows as they were, and the history accepts MILESTONE")
    void v36CarriesA14LedgerAndMarksTheMilestonesForNumbering(org.veridger.database.support.Databases databases) {
        TestSchema created = databases.newSchema();
        JdbcClient jdbc = JdbcClient.create(created.dataSource());
        upTo(created.dataSource(), created.name(), 35).migrate();
        // a 14.2.2 ledger: its migrate leaves the mark of the release line (the upgrade path of this major version)
        TestSchemaServices.markAs1422(created.dataSource(), T0);
        populate14(jdbc);
        List<String> criteriaBefore = rows(jdbc, "SELECT id, id_key, project_id, milestone_id, goal_label, code, "
                + "criterion_text, state, version, created_by FROM milestone_criterion ORDER BY id");
        List<String> historyBefore = rows(jdbc, "SELECT id, occurred_at, entity, entity_id, op, changes, project_id "
                + "FROM history ORDER BY id");
        List<String> linksBefore = rows(jdbc, "SELECT link_key, criterion_id FROM criterion_link ORDER BY link_key");

        assertThat(upTo(created.dataSource(), created.name(), 36).migrate()).containsExactly(36);

        Map<String, List<Long>> orders = new HashMap<>();
        jdbc.sql("SELECT project_id, sort_order FROM milestone").query((rs, n) -> Map.entry(rs.getString(1),
                rs.getLong(2))).list().forEach(e -> orders.computeIfAbsent(e.getKey(), k -> new ArrayList<>())
                .add(e.getValue()));
        assertThat(orders.get("p1")).hasSize(4).doesNotHaveDuplicates().allMatch(value -> value <= 0);
        assertThat(orders.get("p2")).hasSize(1).allMatch(value -> value <= 0);
        assertThat(columnExists(jdbc, created.name(), "milestone_criterion", "milestone_name")).isFalse();
        assertThat(rows(jdbc, "SELECT id, id_key, project_id, milestone_id, goal_label, code, criterion_text, state, "
                + "version, created_by FROM milestone_criterion ORDER BY id")).isEqualTo(criteriaBefore);
        assertThat(rows(jdbc, "SELECT c.id, m.name FROM milestone_criterion c JOIN milestone m ON m.project_id = "
                + "c.project_id AND m.id = c.milestone_id ORDER BY c.id"))
                .containsExactly("P1-C-1|1.0", "P1-C-2|renamed", "P2-C-1|1.0");
        assertThat(rows(jdbc, "SELECT id, occurred_at, entity, entity_id, op, changes, project_id FROM history "
                + "ORDER BY id")).isEqualTo(historyBefore);
        assertThat(rows(jdbc, "SELECT link_key, criterion_id FROM criterion_link ORDER BY link_key")).isEqualTo(linksBefore);

        // the keys of the new table hold: one code per milestone, a milestone of its own project, a link to a criterion
        assertClass23(() -> jdbc.sql("INSERT INTO milestone_criterion (id, id_key, project_id, milestone_id, code, state, "
                + "version, created_by) VALUES ('P1-C-9', 'P1-C-9', 'p1', 'ms:p1:1.0', 'G-1', 'UNKNOWN', 1, 'c:a')")
                .update());
        assertClass23(() -> jdbc.sql("INSERT INTO milestone_criterion (id, id_key, project_id, milestone_id, code, state, "
                + "version, created_by) VALUES ('P1-C-8', 'P1-C-8', 'p1', 'ms:p2:1.0', 'G-8', 'UNKNOWN', 1, 'c:a')")
                .update());
        assertClass23(() -> jdbc.sql("INSERT INTO criterion_link (link_key, criterion_id, task_id, created_by) "
                + "VALUES ('none', 'P9-C-9', 'T', 'c:a')").update());
        assertClass23(() -> jdbc.sql("INSERT INTO milestone_criterion (id, id_key, project_id, code, state, version, "
                + "created_by) VALUES ('P1-C-7', 'P1-C-7', 'p1', 'G-7', 'UNKNOWN', 1, 'c:a')").update());
        jdbc.sql("INSERT INTO milestone_criterion (id, id_key, project_id, milestone_id, code, state, version, created_by) "
                + "VALUES ('P1-C-6', 'P1-C-6', 'p1', '7b0c2f5e-0000-4000-8000-000000000002', 'G-1', 'UNKNOWN', 1, 'c:a')")
                .update();
        // the sort order is unique in a project, so two milestones never share a place
        long taken = orders.get("p1").getFirst();
        assertClass23(() -> jdbc.sql("INSERT INTO milestone (id, project_id, name, status, sort_order) "
                + "VALUES ('dup', 'p1', 'dup', 'ACTIVE', :v)").param("v", taken).update());
        jdbc.sql("INSERT INTO milestone (id, project_id, name, status, sort_order) VALUES ('other', 'p2', 'o', 'ACTIVE', :v)")
                .param("v", taken == orders.get("p2").getFirst() ? taken - 1 : taken).update();
        jdbc.sql("INSERT INTO history (id, occurred_at, author_id, login, actor_assurance, entity, entity_id, op, changes, "
                + "reason, operation_key, project_id) VALUES (3, TIMESTAMP '2026-12-07 10:00:00', 'claude:a', "
                + "'ledger_author', 'DECLARED', 'MILESTONE', 'other', 'CREATE', '{}', 'seed', 'k3', 'p2')").update();
        assertThat(rows(jdbc, "SELECT entity FROM history WHERE id = 3")).containsExactly("MILESTONE");
    }

    @Test
    @DisplayName("MSO-02: a criterion without a milestone of its own project, and a code held twice by one milestone (names drifted apart), stop V36 before it starts with SCHEMA_DATA_CONFLICT naming the checks; nothing is changed and no attempt is recorded")
    void rowsV36CannotCarryStopTheUpgrade(org.veridger.database.support.Databases databases) {
        TestSchema created = databases.newSchema();
        JdbcClient jdbc = JdbcClient.create(created.dataSource());
        upTo(created.dataSource(), created.name(), 35).migrate();
        // a 14.2.2 ledger: its migrate leaves the mark of the release line (the upgrade path of this major version)
        TestSchemaServices.markAs1422(created.dataSource(), T0);
        populate14(jdbc);
        jdbc.sql("""
                INSERT INTO milestone_criterion (id, id_key, project_id, milestone_name, code, state, version, created_by,
                                                 milestone_id) VALUES
                  ('P1-C-3', 'P1-C-3', 'p1', 'gone', 'G-3', 'UNKNOWN', 1, 'claude:a', NULL),
                  ('P1-C-4', 'P1-C-4', 'p1', '1.0-old', 'G-1', 'UNKNOWN', 1, 'claude:a', 'ms:p1:1.0')
                """).update();
        List<String> before = rows(jdbc, "SELECT id, milestone_name, milestone_id FROM milestone_criterion ORDER BY id");

        InfrastructureException refused = catchThrowableOfType(InfrastructureException.class,
                upTo(created.dataSource(), created.name(), 36)::migrate);

        assertThat(refused.code()).isEqualTo(InfrastructureCode.SCHEMA_DATA_CONFLICT);
        assertThat(refused.args()).containsExactly("36", V36_FILE,
                "milestone_criterion.milestone_id_missing=1, milestone_criterion.code_in_two_names=2", "3");
        assertThat(rows(jdbc, "SELECT COUNT(*) FROM schema_history WHERE version = 36")).containsExactly("0");
        assertThat(columnExists(jdbc, created.name(), "milestone", "sort_order")).isFalse();
        assertThat(rows(jdbc, "SELECT id, milestone_name, milestone_id FROM milestone_criterion ORDER BY id"))
                .isEqualTo(before);
    }

    @Test
    @DisplayName("MSO-03: after V36 without granting the application account again, the start check of that account stops with SCHEMA_TABLE_NOT_GRANTED naming milestone_criterion; after the grants are applied again it passes")
    void theStartCheckNamesTheTableTheUpgradeMadeAgain() {
        TestDatabase database = TestDatabase.shared();
        try (TestSchema schema = database.newSchema()) {
            String account = database.settings().appUser();
            schema.allowUsage(account);
            upTo(schema.dataSource(), schema.name(), 35).migrate();
            // a 14.2.2 ledger: its migrate leaves the mark of the release line (the upgrade path of this major version)
            TestSchemaServices.markAs1422(schema.dataSource(), T0);
            grantAsBefore(JdbcClient.create(schema.dataSource()), account);
            // the grant step of this build names the tables of every later file, so the upgrade runs them all
            Path all = filesUpTo(Integer.MAX_VALUE);
            TestSchemaServices.migrator(schema.dataSource(), properties(all, schema.name()), new TestClock(T0)).migrate();
            DataSource app = TestDatabase.scoped(database.appPool(), schema.name());

            InfrastructureException refused = catchThrowableOfType(InfrastructureException.class,
                    TestSchemaServices.verifier(app, properties(all, schema.name()))::verify);
            assertThat(refused.code()).isEqualTo(InfrastructureCode.SCHEMA_TABLE_NOT_GRANTED);
            assertThat(refused.args()).containsExactly("milestone_criterion");

            new GrantApplier(schema.dataSource()).apply(account);
            TestSchemaServices.verifier(app, properties(all, schema.name())).verify();
            assertThat(JdbcClient.create(app).sql("SELECT COUNT(*) FROM milestone_criterion").query(Long.class).single())
                    .isZero();
        }
    }
}
