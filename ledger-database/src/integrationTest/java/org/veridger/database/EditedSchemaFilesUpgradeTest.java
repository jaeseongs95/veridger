// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.database.schema.SchemaMigrator;
import org.veridger.database.support.Databases;
import org.veridger.database.support.LedgerDatabaseExtension;
import org.veridger.database.support.MigrationRows;
import org.veridger.database.support.SchemaFiles;
import org.veridger.database.time.UtcTime;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;
import org.veridger.testplatform.database.ClonedDatabase;
import org.veridger.testplatform.database.TestSql;

/**
 * The schema files that were edited after their release ({@code V80} and {@code V81}: statements that read less). The released
 * texts are kept as they shipped under {@code released}: a database that ran them upgrades without running the files again, and
 * one that runs the files of this build ends with the same data.
 */
@VeridgerKind("MIG")
@ExtendWith(LedgerDatabaseExtension.class)
class EditedSchemaFilesUpgradeTest {

    private static final int BEFORE = 79;
    private static final int LAST_EDITED = 81;
    private static final Instant NOW = Instant.parse("2026-12-27T00:00:00Z");
    private static final List<String> EDITED = List.of("V80__test_links.sql", "V81__skips_move_no_state.sql");

    @TempDir
    Path temp;

    /** A database of the schema before the edited files. */
    private record Ledger(DataSource owner, String schema, JdbcClient jdbc) {
    }

    private Ledger before(Databases databases) {
        ClonedDatabase copy = databases.newDatabaseAt(BEFORE);
        DataSource owner = Databases.tablesOf(copy);
        JdbcClient jdbc = TestSql.client(owner);
        return new Ledger(owner, jdbc.sql("SELECT current_schema()").query(String.class).single(), jdbc);
    }

    private static SchemaMigrator migrator(Ledger ledger, Path files) {
        return SchemaFiles.migrator(ledger.owner(), ledger.schema(), files.toUri().toString(), NOW);
    }

    /** The files of the release that shipped the earlier texts, up to the last edited one. */
    private Path released() throws IOException {
        Path files = SchemaFiles.shippedUpTo(temp.resolve("released"), LAST_EDITED);
        for (String name : EDITED) {
            Files.writeString(files.resolve(name), new ClassPathResource("org/veridger/database/released/" + name)
                    .getContentAsString(StandardCharsets.UTF_8).replace("\r\n", "\n"), StandardCharsets.UTF_8);
        }
        return files;
    }

    private static List<String> appliedDigests(Ledger ledger) {
        return ledger.jdbc().sql("SELECT digest FROM schema_history WHERE version IN (80, 81) ORDER BY version, attempt")
                .query(String.class).list();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-MIG-NEWK701")
    @Test
    @DisplayName("a database that ran the released texts of the edited files upgrades with the files of this build, which "
            + "do not run them again")
    void aDatabaseOfTheReleasedTextsUpgrades(Databases databases) throws IOException {
        Ledger ledger = before(databases);
        assertThat(migrator(ledger, released()).migrate()).containsExactly(80, 81);
        List<String> digests = appliedDigests(ledger);

        Path current = SchemaFiles.shippedUpTo(temp.resolve("current"), Integer.MAX_VALUE);
        assertThat(migrator(ledger, current).migrate()).startsWith(82).doesNotContain(80, 81);

        assertThat(appliedDigests(ledger)).isEqualTo(digests);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-MIG-NEWK702")
    @Test
    @DisplayName("an edited file is refused for a database that applied a text that was never released")
    void anUnknownTextOfAnEditedFileIsRefused(Databases databases) throws IOException {
        Ledger ledger = before(databases);
        migrator(ledger, released()).migrate();
        ledger.jdbc().sql("UPDATE schema_history SET digest = :digest WHERE version = 80").param("digest", "0".repeat(64))
                .update();
        Path current = SchemaFiles.shippedUpTo(temp.resolve("current"), Integer.MAX_VALUE);

        InfrastructureException refused = catchThrowableOfType(InfrastructureException.class,
                () -> migrator(ledger, current).migrate());

        assertThat(refused.code()).isEqualTo(InfrastructureCode.SCHEMA_DIGEST_MISMATCH);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-MIG-NEWK703")
    @Test
    @DisplayName("the edited files leave the same requests, case states and counts over V79 as the released texts did")
    void theEditedFilesLeaveTheSameData(Databases databases) throws IOException {
        Ledger earlier = before(databases);
        Ledger edited = before(databases);
        seed(earlier.jdbc());
        seed(edited.jdbc());

        migrator(earlier, released()).migrate();
        migrator(edited, SchemaFiles.shippedUpTo(temp.resolve("edited"), LAST_EDITED)).migrate();

        for (String table : List.of("test_case_demand", "test_case_state", "test_ms_summary")) {
            assertThat(rows(edited, table)).as(table).isNotEmpty().isEqualTo(rows(earlier, table));
        }
        assertThat(rows(edited, "test_case_demand")).hasSize(2);
    }

    private static List<Map<String, Object>> rows(Ledger ledger, String table) {
        return ledger.jdbc().sql("SELECT * FROM " + table + " ORDER BY 1, 2, 3").query().listOfRows();
    }

    /**
     * A case that got another number, with requests under both numbers, a pass under the earlier number and a later skip; and a
     * case that was only skipped.
     */
    private static void seed(JdbcClient jdbc) {
        MigrationRows.addProject(jdbc, "P", false, NOW);
        MigrationRows.addRun(jdbc, "P", 1, "LOCAL", NOW.plusSeconds(1));
        MigrationRows.addRun(jdbc, "P", 2, "LOCAL", NOW.plusSeconds(2));
        for (int no = 1; no <= 3; no++) {
            jdbc.sql("INSERT INTO test_case (id, project_id, kind_code, kind_seq, case_no, title, purpose, test_ref_key, state, "
                    + "version, created_by, created_at, updated_by, updated_at) VALUES (:id, 'P', 'CLI', :no, :no, 'Case', "
                    + "'Purpose', :id, :state, 0, 'claude:a', :at, 'claude:a', :at)").param("id", "C" + no).param("no", no)
                    .param("state", no == 1 ? "RETIRED" : "ACTIVE").param("at", UtcTime.toDb(NOW)).update();
        }
        jdbc.sql("INSERT INTO test_case_alias (project_id, old_case_id, new_case_id, recorded_by, recorded_at) "
                + "VALUES ('P', 'C1', 'C2', 'user:owner', :at)").param("at", UtcTime.toDb(NOW)).update();
        jdbc.sql("INSERT INTO history (id, occurred_at, author_id, login, actor_assurance, entity, entity_id, op, changes, "
                + "reason, operation_key) VALUES (1, :at, 'claude:a', 'ledger_reviewer', 'DECLARED', 'TASK', 'T1', 'CREATE', "
                + "'{}', 'a reason that is long', 'op-1')").param("at", UtcTime.toDb(NOW)).update();
        // T1 is asked for both numbers, T2 for the earlier one only
        for (String[] demand : new String[][] {{"T1", "C1"}, {"T1", "C2"}, {"T2", "C1"}}) {
            jdbc.sql("INSERT INTO test_case_demand (owner_entity, owner_id, case_id, project_id, history_id) "
                    + "VALUES ('TASK', :owner, :case, 'P', 1)").param("owner", demand[0]).param("case", demand[1]).update();
        }
        result(jdbc, "C1", 1, "PASS");
        result(jdbc, "C2", 2, "SKIP");
        result(jdbc, "C3", 2, "SKIP");
        state(jdbc, "C2");
        state(jdbc, "C3");
        jdbc.sql("INSERT INTO test_ms_summary (project_id, milestone_id, member_count, pass_count, fail_count, not_run_count, "
                + "publish_seq, version) VALUES ('P', 'P-M', 2, 0, 0, 2, 2, 1)").update();
    }

    private static void result(JdbcClient jdbc, String caseId, int run, String outcome) {
        jdbc.sql("INSERT INTO test_result (run_id, case_id, shard_no, outcome, flaky_flag, attempts) "
                + "VALUES (:run, :case, 1, :outcome, 0, 1)").param("run", "P-R" + run).param("case", caseId)
                .param("outcome", outcome).update();
    }

    /** The state that a release before V81 wrote for a skip in the second run. */
    private static void state(JdbcClient jdbc, String caseId) {
        jdbc.sql("INSERT INTO test_case_state (project_id, milestone_id, case_id, outcome, flaky_flag, last_run_id, "
                + "publish_seq, result_at, non_ci_outcome, non_ci_flaky_flag, non_ci_run_id, non_ci_publish_seq, "
                + "non_ci_result_at) VALUES ('P', 'P-M', :case, 'SKIP', 0, 'P-R2', 2, :at, 'SKIP', 0, 'P-R2', 2, :at)")
                .param("case", caseId).param("at", UtcTime.toDb(NOW.plusSeconds(2))).update();
        jdbc.sql("INSERT INTO test_case_milestone (project_id, case_id, milestone_id, disabled_flag, linked_seq, linked_by, "
                + "linked_at) VALUES ('P', :case, 'P-M', 0, 0, 'claude:a', :at)").param("case", caseId)
                .param("at", UtcTime.toDb(NOW)).update();
    }
}
