// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.sql.DataSource;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.veridger.database.schema.GrantApplier;
import org.veridger.database.schema.MigrationFile;
import org.veridger.database.schema.SchemaMigrator;
import org.veridger.database.schema.SchemaProperties;
import org.veridger.database.support.LedgerDatabaseExtension;
import org.veridger.testing.database.TestDatabase;
import org.veridger.testing.database.TestSchema;
import org.veridger.testing.database.TestSchemaServices;

/**
 * ADR-01 .. ADR-04: the upgrade of a database of the file before (schema V36) that holds data to V37 (architecture decision
 * records), on the PostgreSQL of the test PC in a schema of its own. The rows of the earlier versions come through, every
 * project starts numbering records at 1, the shared CHECK lists that V37 writes again accept every earlier value and the
 * new ones and still refuse an unknown one, the table keeps the rules of a record (decided date, supersede pairing, same
 * project) by itself, and the application account gets the rights of the grant template only after the grant step.
 */
@ExtendWith(LedgerDatabaseExtension.class)
class AdrUpgradeTest {

    private static final Instant T0 = Instant.parse("2026-12-01T10:00:00Z");

    /** The history entities that a database before V37 holds (MILESTONE is the one the file before adds). */
    private static final List<String> EARLIER_ENTITIES = List.of("ISSUE", "SPEC", "TASK", "CRITERION", "DELIVERABLE",
            "ISSUE_TASK", "ISSUE_SPEC", "SPEC_TASK", "ISSUE_RELATION", "CRITERION_LINK", "ISSUE_CASE", "MILESTONE");

    private static final List<String> EARLIER_SCOPES = List.of("ISSUE", "SPEC", "TASK", "DELIVERABLE", "VERIFY",
            "ISSUE_CREATE", "ISSUE_UPDATE", "SPEC_CREATE", "SPEC_UPDATE", "TASK_CREATE", "TASK_UPDATE",
            "CRITERION_CREATE", "CRITERION_UPDATE", "DELIVERABLE_ADD", "DELIVERABLE_EDIT", "MILESTONE_CREATE",
            "MILESTONE_UPDATE");

    private static final List<String> EARLIER_OPERATIONS = List.of("SAVE", "TRANSITION", "RECORD_DELIVERABLE",
            "RECORD_CASE", "LINK", "CORRECT", "BATCH");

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

    private static void seedBefore(JdbcClient jdbc) {
        Timestamp ts = Timestamp.from(T0);
        jdbc.sql("""
                INSERT INTO project (id, code, title, next_issue_no, next_spec_no, next_task_no, version, created_by)
                VALUES ('alpha', 'ALPHA', 'Alpha', 3, 2, 1, 4, 'user:owner'),
                       ('beta', 'BETA', 'Beta', 0, 0, 0, 1, 'user:owner')
                """).update();
        jdbc.sql("""
                INSERT INTO issue (id, project_id, title, category, severity, status, symptom, root_cause, version,
                                   created_at, updated_at, created_by)
                VALUES ('ALPHA-I-0001', 'alpha', 'An issue', 'PROCESS', 'P1', 'OPEN', 's', 'c', 1, :ts, :ts, 'user:owner')
                """).param("ts", ts).update();
        jdbc.sql("INSERT INTO milestone (id, project_id, name, status) VALUES ('alpha|1.0', 'alpha', '1.0', 'ACTIVE')")
                .update();
        jdbc.sql("INSERT INTO milestone_item (project_id, milestone_id, item_kind, item_id) "
                + "VALUES ('alpha', 'alpha|1.0', 'issue', 'ALPHA-I-0001')").update();
        long id = 100;
        for (String entity : EARLIER_ENTITIES) {
            insertHistory(jdbc, id++, entity);
        }
        long grant = 100;
        for (String scope : EARLIER_SCOPES) {
            insertGrant(jdbc, grant++, scope);
        }
        for (String operation : EARLIER_OPERATIONS) {
            insertReceipt(jdbc, "before-" + operation, operation);
        }
    }

    private static int insertHistory(JdbcClient jdbc, long id, String entity) {
        return jdbc.sql("INSERT INTO history (id, occurred_at, author_id, login, actor_assurance, entity, entity_id, op, "
                + "changes, reason, operation_key) VALUES (:id, :ts, 'claude:a', 'ledger_author', 'DECLARED', :entity, "
                + "'X', 'CREATE', '{}', 'a reason of length', :key)")
                .param("id", id).param("ts", Timestamp.from(T0)).param("entity", entity).param("key", "h-" + id)
                .update();
    }

    private static int insertGrant(JdbcClient jdbc, long id, String scope) {
        return jdbc.sql("INSERT INTO session_grant (id, author_id, project_id, grant_scope, granted_by, granted_at, "
                + "active_key) VALUES (:id, 'claude:a', 'alpha', :scope, 'user:owner', :ts, :key)")
                .param("id", id).param("scope", scope).param("ts", Timestamp.from(T0)).param("key", "g-" + id)
                .update();
    }

    private static int insertReceipt(JdbcClient jdbc, String key, String operation) {
        return jdbc.sql("INSERT INTO request_receipt (operation_key, operation, payload_sha256, author_id, login, "
                + "created_at) VALUES (:key, :op, :sha, 'claude:a', 'ledger_author', :ts)")
                .param("key", key).param("op", operation).param("sha", "0".repeat(64)).param("ts", Timestamp.from(T0))
                .update();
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

    private static Map<String, List<String>> snapshot(JdbcClient jdbc) {
        Map<String, List<String>> data = new TreeMap<>();
        data.put("project", rows(jdbc, "SELECT id, code, title, next_issue_no, next_spec_no, next_task_no, version "
                + "FROM project ORDER BY id"));
        data.put("history", rows(jdbc, "SELECT id, entity, entity_id, op FROM history ORDER BY id"));
        data.put("session_grant", rows(jdbc, "SELECT id, grant_scope, active_key FROM session_grant ORDER BY id"));
        data.put("request_receipt", rows(jdbc, "SELECT operation_key, operation FROM request_receipt "
                + "ORDER BY operation_key"));
        data.put("milestone_item", rows(jdbc, "SELECT milestone_id, item_kind, item_id FROM milestone_item "
                + "ORDER BY item_id"));
        return data;
    }

    private static int insertAdr(JdbcClient jdbc, String id, String project, long no, String status, Instant decided,
            String supersededBy) {
        return jdbc.sql("INSERT INTO adr (id, project_id, adr_no, title, status, decided_at, superseded_by, version, "
                + "created_at, updated_at, created_by) VALUES (:id, :project, :no, 'A decision', :status, :decided, "
                + ":by, 1, :ts, :ts, 'claude:a')")
                .param("id", id).param("project", project).param("no", no).param("status", status)
                .param("decided", decided == null ? null : Timestamp.from(decided)).param("by", supersededBy)
                .param("ts", Timestamp.from(T0)).update();
    }

    @Test
    @DisplayName("ADR-01: a V36 database with projects, an issue in a milestone, history rows of every earlier entity, grants of every earlier scope and receipts of every earlier operation migrates to V37 with every row unchanged and every project numbering records from 0; the four shared CHECK lists accept every earlier value and the new ones and refuse an unknown one")
    void earlierDataSurvivesAndTheSharedChecksTakeOldAndNewValues() throws IOException {
        try (TestSchema schema = TestDatabase.shared().newSchema()) {
            DataSource owner = schema.dataSource();
            JdbcClient jdbc = JdbcClient.create(owner);
            assertThat(migrator(owner, shippedFilesUpTo(36)).migrate()).endsWith(36);
            seedBefore(jdbc);
            Map<String, List<String>> before = snapshot(jdbc);

            assertThat(migrator(owner, shippedFilesUpTo(37)).migrate()).containsExactly(37);

            assertThat(snapshot(jdbc)).isEqualTo(before);
            assertThat(rows(jdbc, "SELECT id, next_adr_no FROM project ORDER BY id")).containsExactly("alpha,0", "beta,0");
            assertThat(jdbc.sql("SELECT COUNT(*) FROM adr").query(Long.class).single()).isZero();

            long id = 1_000;
            List<String> entities = new ArrayList<>(EARLIER_ENTITIES);
            entities.addAll(List.of("ADR", "ADR_LINK"));
            for (String entity : entities) {
                assertThat(insertHistory(jdbc, id++, entity)).as(entity).isEqualTo(1);
            }
            long unknownHistory = id;
            assertThatThrownBy(() -> insertHistory(jdbc, unknownHistory, "VERIFICATION"))
                    .isInstanceOf(DataIntegrityViolationException.class);

            long grant = 1_000;
            List<String> scopes = new ArrayList<>(EARLIER_SCOPES);
            scopes.addAll(List.of("ADR_CREATE", "ADR_UPDATE"));
            for (String scope : scopes) {
                assertThat(insertGrant(jdbc, grant++, scope)).as(scope).isEqualTo(1);
            }
            long unknownGrant = grant;
            assertThatThrownBy(() -> insertGrant(jdbc, unknownGrant, "ADR"))
                    .isInstanceOf(DataIntegrityViolationException.class);

            List<String> operations = new ArrayList<>(EARLIER_OPERATIONS);
            operations.add("ADR_SAVE");
            for (String operation : operations) {
                assertThat(insertReceipt(jdbc, "after-" + operation, operation)).as(operation).isEqualTo(1);
            }
            assertThatThrownBy(() -> insertReceipt(jdbc, "after-unknown", "ADR_LINK"))
                    .isInstanceOf(DataIntegrityViolationException.class);

            assertThat(insertAdr(jdbc, "ALPHA-ADR-0001", "alpha", 1, "PROPOSED", null, null)).isEqualTo(1);
            assertThat(jdbc.sql("INSERT INTO milestone_item (project_id, milestone_id, item_kind, item_id) "
                    + "VALUES ('alpha', 'alpha|1.0', 'adr', 'ALPHA-ADR-0001')").update()).isEqualTo(1);
            assertThatThrownBy(() -> jdbc.sql("INSERT INTO milestone_item (project_id, milestone_id, item_kind, "
                    + "item_id) VALUES ('alpha', 'alpha|1.0', 'criterion', 'X')").update())
                    .isInstanceOf(DataIntegrityViolationException.class);
        }
    }

    @Test
    @DisplayName("ADR-02: the adr table keeps the rules of a record by itself: a proposed record has no decided date and a decided one has one, only a superseded record names its successor and never itself, the successor is a record of the same project, numbers are positive and unique per project, and an unknown status is refused")
    void theTableKeepsTheRulesOfARecord() throws IOException {
        try (TestSchema schema = TestDatabase.shared().newSchema()) {
            DataSource owner = schema.dataSource();
            JdbcClient jdbc = JdbcClient.create(owner);
            migrator(owner, shippedFilesUpTo(37)).migrate();
            seedBefore(jdbc);
            Instant decided = T0.plusSeconds(60);
            assertThat(insertAdr(jdbc, "ALPHA-ADR-0001", "alpha", 1, "ACCEPTED", decided, null)).isEqualTo(1);
            assertThat(insertAdr(jdbc, "ALPHA-ADR-0002", "alpha", 2, "SUPERSEDED", decided, "ALPHA-ADR-0001"))
                    .isEqualTo(1);
            assertThat(insertAdr(jdbc, "BETA-ADR-0001", "beta", 1, "ACCEPTED", decided, null)).isEqualTo(1);
            assertThat(insertAdr(jdbc, "ALPHA-ADR-0003", "alpha", 3, "PROPOSED", null, null)).isEqualTo(1);

            List<Runnable> refused = List.of(
                    () -> insertAdr(jdbc, "ALPHA-ADR-0010", "alpha", 10, "PROPOSED", decided, null),
                    () -> insertAdr(jdbc, "ALPHA-ADR-0011", "alpha", 11, "ACCEPTED", null, null),
                    () -> insertAdr(jdbc, "ALPHA-ADR-0012", "alpha", 12, "SUPERSEDED", decided, null),
                    () -> insertAdr(jdbc, "ALPHA-ADR-0013", "alpha", 13, "DEPRECATED", decided, "ALPHA-ADR-0001"),
                    () -> insertAdr(jdbc, "ALPHA-ADR-0014", "alpha", 14, "SUPERSEDED", decided, "ALPHA-ADR-0014"),
                    () -> insertAdr(jdbc, "ALPHA-ADR-0015", "alpha", 15, "SUPERSEDED", decided, "BETA-ADR-0001"),
                    () -> insertAdr(jdbc, "ALPHA-ADR-0016", "alpha", 16, "SUPERSEDED", decided, "ALPHA-ADR-9999"),
                    () -> insertAdr(jdbc, "ALPHA-ADR-0017", "alpha", 0, "PROPOSED", null, null),
                    () -> insertAdr(jdbc, "ALPHA-ADR-0018", "alpha", 1, "PROPOSED", null, null),
                    () -> insertAdr(jdbc, "ALPHA-ADR-0019", "alpha", 19, "OPEN", null, null),
                    () -> insertAdr(jdbc, "GAMMA-ADR-0001", "gamma", 1, "PROPOSED", null, null));
            for (int i = 0; i < refused.size(); i++) {
                Runnable insert = refused.get(i);
                assertThatThrownBy(insert::run).as("refused insert %d", i)
                        .isInstanceOf(DataIntegrityViolationException.class);
            }
            assertThat(jdbc.sql("SELECT COUNT(*) FROM adr").query(Long.class).single()).isEqualTo(4);
        }
    }

    @Test
    @DisplayName("ADR-03: a link row names exactly one issue, specification or task that exists, and the record it belongs to exists")
    void aLinkRowNamesExactlyOneExistingTarget() throws IOException {
        try (TestSchema schema = TestDatabase.shared().newSchema()) {
            DataSource owner = schema.dataSource();
            JdbcClient jdbc = JdbcClient.create(owner);
            migrator(owner, shippedFilesUpTo(37)).migrate();
            seedBefore(jdbc);
            insertAdr(jdbc, "ALPHA-ADR-0001", "alpha", 1, "PROPOSED", null, null);
            String insert = "INSERT INTO adr_link (link_key, adr_id, issue_id, spec_id, task_id, created_by) "
                    + "VALUES (:key, :adr, :issue, :spec, :task, 'claude:a')";
            assertThat(jdbc.sql(insert).param("key", "k1").param("adr", "ALPHA-ADR-0001").param("issue", "ALPHA-I-0001")
                    .param("spec", null).param("task", null).update()).isEqualTo(1);
            Map<String, String[]> refused = new LinkedHashMap<>();
            refused.put("no target", new String[] {"ALPHA-ADR-0001", null, null, null});
            refused.put("two targets", new String[] {"ALPHA-ADR-0001", "ALPHA-I-0001", null, "ALPHA-T-0001"});
            refused.put("unknown issue", new String[] {"ALPHA-ADR-0001", "ALPHA-I-0404", null, null});
            refused.put("unknown spec", new String[] {"ALPHA-ADR-0001", null, "ALPHA-S-0404", null});
            refused.put("unknown task", new String[] {"ALPHA-ADR-0001", null, null, "ALPHA-T-0404"});
            refused.put("unknown record", new String[] {"ALPHA-ADR-0404", "ALPHA-I-0001", null, null});
            int n = 2;
            for (Map.Entry<String, String[]> entry : refused.entrySet()) {
                String[] row = entry.getValue();
                String key = "k" + n++;
                assertThatThrownBy(() -> jdbc.sql(insert).param("key", key).param("adr", row[0])
                        .param("issue", row[1]).param("spec", row[2]).param("task", row[3]).update())
                        .as(entry.getKey()).isInstanceOf(DataIntegrityViolationException.class);
            }
        }
    }

    @Test
    @DisplayName("ADR-04: after the upgrade of a granted V36 database the application account has no right on the two new tables until the grant step runs; then it has exactly SELECT, INSERT and UPDATE on adr (no DELETE: a record is never removed) and SELECT, INSERT and DELETE on adr_link, and its rights on every earlier table are those it had before")
    void theUpgradeGrantsLeastPrivilege() throws IOException {
        TestDatabase database = TestDatabase.shared();
        String account = database.settings().appUser();
        try (TestSchema schema = database.newSchema()) {
            schema.allowUsage(account);
            DataSource owner = schema.dataSource();
            JdbcClient jdbc = JdbcClient.create(owner);
            migrator(owner, shippedFilesUpTo(36)).migrate();
            String template = new ClassPathResource(GrantApplier.TEMPLATE, AdrUpgradeTest.class.getClassLoader())
                    .getContentAsString(StandardCharsets.UTF_8);
            // the grants of a 15.0 install before the decision records: the template's lines for the tables of V36
            Set<String> existing = Set.copyOf(jdbc.sql("SELECT table_name FROM information_schema.tables "
                    + "WHERE table_schema = current_schema()").query(String.class).list());
            Pattern onTable = Pattern.compile(" ON (\\w+) TO ");
            template.lines().filter(line -> line.startsWith("GRANT ")).filter(line -> {
                Matcher table = onTable.matcher(line);
                return table.find() && existing.contains(table.group(1));
            }).map(line -> line.replace("${dml_account}", account).replace(";", ""))
                    .forEach(statement -> jdbc.sql(statement).update());
            Map<String, TreeSet<String>> before = rights(jdbc, schema.name(), account);
            assertThat(before).containsKey("issue").doesNotContainKeys("adr", "adr_link");

            migrator(owner, shippedFilesUpTo(37)).migrate();
            assertThat(rights(jdbc, schema.name(), account)).as("the migration grants nothing").isEqualTo(before);
            // the grant template is that of the latest schema, which the operator's step runs after every file is applied;
            // the tables of the later files get their own rights, which their own tests check
            migrator(owner, shippedFilesUpTo(Integer.MAX_VALUE)).migrate();

            new GrantApplier(owner).apply(account);
            Map<String, TreeSet<String>> expected = new TreeMap<>(before);
            expected.put("adr", new TreeSet<>(List.of("INSERT", "SELECT", "UPDATE")));
            expected.put("adr_link", new TreeSet<>(List.of("DELETE", "INSERT", "SELECT")));
            Map<String, TreeSet<String>> after = rights(jdbc, schema.name(), account);
            assertThat(after).containsKeys(expected.keySet().toArray(String[]::new));
            Map<String, TreeSet<String>> earlierAndAdr = new TreeMap<>(after);
            earlierAndAdr.keySet().retainAll(expected.keySet());
            assertThat(earlierAndAdr).isEqualTo(expected);
        }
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
