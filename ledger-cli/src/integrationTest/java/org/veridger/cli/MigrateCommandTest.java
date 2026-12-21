// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.cli.support.CliExtension;
import org.veridger.cli.support.CliExtension.Cli;
import org.veridger.cli.support.CliExtension.Outcome;
import org.veridger.cli.support.EnglishMessages;
import org.veridger.cli.support.RecordingOutput;
import org.veridger.cli.support.TestLedgerDatabase;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;

/**
 * CLI-003 and CLI-004 (the schema runner through the command; the runner itself is SCH-001, SCH-002), CLI-038 (a command that
 * is not {@code migrate} on a database that is not up to date) and CLI-042 (a migration that stops). The database is a schema of
 * its own in the PostgreSQL of the test PC; the application context is the real one with that database as its DataSource.
 */
@ExtendWith({ OutputCaptureExtension.class, CliExtension.class, EnglishMessages.class })
class MigrateCommandTest {

    private static final String USER = "alice";
    private static final Pattern FILE_NAME = Pattern.compile("V([0-9]+)__.*\\.sql");
    private static final String HISTORY = "SELECT version, attempt, script, digest, applied_at, outcome FROM schema_history "
            + "ORDER BY version, attempt";

    @TempDir
    Path tmp;

    private TestLedgerDatabase database;

    @BeforeEach
    void emptyDatabase() {
        database = TestLedgerDatabase.empty();
    }

    @AfterEach
    void close() {
        database.close();
    }

    private Outcome run(Cli cli, RecordingOutput output, String... args) {
        return cli.withDatabase(database.dataSource()).withArguments("--ledger.schema.name=" + database.schemaName())
                .asProcessUser(USER)
                .run(tmp.resolve("secrets"), null, output, args);
    }

    /** The files of the schema as an independent reader sees them: name and SHA-256 of the text with LF line ends. */
    private static Map<String, String> schemaFiles() throws Exception {
        Map<String, String> digests = new java.util.TreeMap<>(Comparator.comparingInt(MigrateCommandTest::version));
        for (Resource resource : new PathMatchingResourcePatternResolver().getResources("classpath:db/V*.sql")) {
            String text = resource.getContentAsString(StandardCharsets.UTF_8).replace("\r\n", "\n");
            digests.put(Objects.requireNonNull(resource.getFilename()), HexFormat.of().formatHex(sha256(text.getBytes(StandardCharsets.UTF_8))));
        }
        return digests;
    }

    private static int version(String fileName) {
        Matcher matcher = FILE_NAME.matcher(fileName);
        assertThat(matcher.matches()).as(fileName).isTrue();
        return Integer.parseInt(matcher.group(1));
    }

    private static byte[] sha256(byte[] bytes) throws NoSuchAlgorithmException {
        return MessageDigest.getInstance("SHA-256").digest(bytes);
    }

    private String dataDigest() throws NoSuchAlgorithmException {
        StringBuilder all = new StringBuilder();
        all.append("common_code").append(database.jdbc().sql("SELECT * FROM common_code").query().listOfRows());
        all.append("code_revision").append(database.jdbc().sql("SELECT * FROM code_revision").query().listOfRows());
        all.append("id_counter").append(database.jdbc().sql("SELECT * FROM id_counter").query().listOfRows());
        all.append("project").append(database.jdbc().sql("SELECT * FROM project").query().listOfRows());
        all.append("owner_audit").append(database.jdbc().sql("SELECT * FROM owner_audit").query().listOfRows());
        return HexFormat.of().formatHex(sha256(all.toString().getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    @DisplayName("CLI-003 migrate on an empty database applies every V file in numeric order: one schema_history row per file (attempt 1), outcome SUCCEEDED, the script name and the SHA-256 of an independent reader, applied_at in UTC; exit 0")
    void migratesAnEmptyDatabase(Cli cli) throws Exception {
        RecordingOutput output = new RecordingOutput();
        Instant before = Instant.now().minus(Duration.ofMinutes(1));

        Outcome result = run(cli, output, "migrate");

        assertThat(result.exitCode()).isZero();
        assertThat(result.failure()).isNull();
        Map<String, String> files = schemaFiles();
        assertThat(files).hasSizeGreaterThanOrEqualTo(3);
        List<Map<String, @Nullable Object>> history = database.jdbc().sql(HISTORY).query().listOfRows();
        assertThat(history).hasSize(files.size());
        List<String> names = new ArrayList<>(files.keySet());
        for (int i = 0; i < history.size(); i++) {
            Map<String, @Nullable Object> row = history.get(i);
            assertThat(((Number) Objects.requireNonNull(row.get("version"))).intValue()).isEqualTo(i + 1);
            assertThat(((Number) Objects.requireNonNull(row.get("attempt"))).intValue()).isEqualTo(1);
            assertThat(row.get("script")).isEqualTo(names.get(i));
            assertThat(row.get("digest")).isEqualTo(files.get(names.get(i)));
            assertThat(row.get("outcome")).isEqualTo("SUCCEEDED");
            Instant appliedAt = ((Timestamp) Objects.requireNonNull(row.get("applied_at"))).toLocalDateTime().toInstant(java.time.ZoneOffset.UTC);
            assertThat(appliedAt).isBetween(before, Instant.now().plus(Duration.ofMinutes(1)));
        }
        assertThat(output.info()).contains(String.valueOf(files.size())).contains("V1").contains("V" + files.size());
    }

    @Test
    @DisplayName("CLI-004 migrate again changes nothing: exit 0, the output says the schema is up to date, the history rows and the data are exactly as they were")
    void migratesAnUpToDateDatabaseAgain(Cli cli) throws Exception {
        assertThat(run(cli, new RecordingOutput(), "migrate").exitCode()).isZero();
        List<Map<String, @Nullable Object>> historyBefore = database.jdbc().sql(HISTORY).query().listOfRows();
        String dataBefore = dataDigest();
        RecordingOutput output = new RecordingOutput();

        Outcome again = run(cli, output, "migrate");

        assertThat(again.exitCode()).isZero();
        assertThat(again.failure()).isNull();
        assertThat(database.jdbc().sql(HISTORY).query().listOfRows()).isEqualTo(historyBefore);
        assertThat(dataDigest()).isEqualTo(dataBefore);
        assertThat(output.info()).contains("up to date");
    }

    @Test
    @DisplayName("CLI-038 a command that needs the schema on a database without it is SCHEMA_NOT_READY (exit 1) naming the migrate command; nothing is created")
    void otherCommandsRefuseAnUnmigratedDatabase(Cli cli, CapturedOutput captured) {
        Outcome result = run(cli, new RecordingOutput(), "project-add", "e2e", "E2E", "End-to-end test project");

        assertThat(result.exitCode()).isEqualTo(ExitStatus.FAILURE.code());
        assertThat(result.code()).contains(ErrorCode.SCHEMA_NOT_READY);
        assertThat(captured.getAll()).contains("migrate");
        assertThat(database.jdbc().sql("SELECT COUNT(*) AS n FROM information_schema.tables WHERE table_schema = ? "
                + "AND table_name = 'schema_history'").param(database.schemaName()).query().singleRow().get("n"))
                .isEqualTo(0L);
    }

    @Test
    @DisplayName("CLI-038 the same command after migrate works")
    void afterMigrateTheCommandWorks(Cli cli) {
        assertThat(run(cli, new RecordingOutput(), "migrate").exitCode()).isZero();

        Outcome result = run(cli, new RecordingOutput(), "project-add", "e2e", "E2E", "End-to-end test project");

        assertThat(result.exitCode()).isZero();
        assertThat(database.jdbc().sql("SELECT id FROM project").query().listOfRows()).hasSize(1);
    }

    @Test
    @DisplayName("CLI-042 a schema file whose digest differs from the applied one stops migrate: MIGRATION_FAILED (exit 1) naming the file, before anything is applied, and no row is added to schema_history")
    void aChangedFileStopsTheMigration(Cli cli, CapturedOutput captured) {
        assertThat(run(cli, new RecordingOutput(), "migrate").exitCode()).isZero();
        assertThat(database.jdbc().sql("UPDATE schema_history SET digest = ? WHERE version = 1")
                .param("f".repeat(64)).update()).isEqualTo(1);
        List<Map<String, @Nullable Object>> before = database.jdbc().sql(HISTORY).query().listOfRows();

        Outcome result = run(cli, new RecordingOutput(), "migrate");

        assertThat(result.exitCode()).isEqualTo(ExitStatus.FAILURE.code());
        assertThat(result.code()).contains(ErrorCode.MIGRATION_FAILED);
        // the failure of the database module is an InfrastructureException with a code; its summary names the code and the file
        assertThat(captured.getAll()).contains("SCHEMA_DIGEST_MISMATCH").contains("V1");
        assertThat(database.jdbc().sql(HISTORY).query().listOfRows())
                .as("a changed file is no attempt: no row is added or changed").isEqualTo(before);
    }

    @Test
    @DisplayName("CMP-17 migrate on a database with a project that a release before 17.0.2 migrated last (its history ends at V55) stops with UPGRADE_PATH_REFUSED (exit 1) naming V55, 17.0.2 and V56 and the steps, before anything is applied: no row is added to schema_history")
    void anOlderDatabaseIsToldToUpgradeStepByStep(Cli cli, CapturedOutput captured) {
        assertThat(run(cli, new RecordingOutput(), "migrate").exitCode()).isZero();
        assertThat(run(cli, new RecordingOutput(), "project-add", "older", "OLD", "A project of an older release").exitCode())
                .isZero();
        database.jdbc().sql("DELETE FROM schema_history WHERE version >= 56").update();
        List<Map<String, @Nullable Object>> before = database.jdbc().sql(HISTORY).query().listOfRows();

        Outcome result = run(cli, new RecordingOutput(), "migrate");

        assertThat(result.exitCode()).isEqualTo(ExitStatus.FAILURE.code());
        assertThat(result.code()).contains(ErrorCode.UPGRADE_PATH_REFUSED);
        assertThat(result.refusal().orElseThrow().arguments()).containsExactly("55", "17.0.2", "56");
        assertThat(captured.getAll()).contains("Run the migrate of 17.0.2 once first");
        assertThat(database.jdbc().sql(HISTORY).query().listOfRows()).as("nothing was applied").isEqualTo(before);
    }

    @Test
    @DisplayName("migrate gives every milestone carried over with a name the name rule cannot address (over 100 characters, white space at an end, a control character) a unique name the rule addresses, prints each rename and audits it under the CLI actor; a second migrate renames nothing")
    void migrateRepairsCarriedOverMilestoneNames(Cli cli) {
        assertThat(run(cli, new RecordingOutput(), "migrate").exitCode()).isZero();
        assertThat(run(cli, new RecordingOutput(), "project-add", "legacy", "LEG", "Carried milestones").exitCode()).isZero();
        String longName = "v".repeat(110);
        database.jdbc().sql("INSERT INTO milestone (id, project_id, name, description, status, sort_order) VALUES "
                + "('ms-a', 'legacy', ?, NULL, 'ACTIVE', -1), ('ms-b', 'legacy', ' 1.0', NULL, 'ACTIVE', -2), "
                + "('ms-c', 'legacy', '1.0', NULL, 'ACTIVE', -3), ('ms-d', 'legacy', ?, NULL, 'ACTIVE', -4)")
                .params(longName, " ev\u001b[2Jil").update();
        RecordingOutput output = new RecordingOutput();

        Outcome result = run(cli, output, "migrate");

        assertThat(result.exitCode()).isZero();
        assertThat(database.jdbc().sql("SELECT id, name FROM milestone WHERE project_id = 'legacy' ORDER BY id")
                .query().listOfRows())
                .extracting(row -> row.get("id") + "=" + row.get("name"))
                .containsExactly("ms-a=" + "v".repeat(100), "ms-b=1.0 (2)", "ms-c=1.0", "ms-d=ev[2Jil");
        assertThat(output.info()).contains("ms-a", "ms-b", "1.0 (2)").contains(longName)
                .as("a control character of an old name is printed as ?").contains("ev?[2Jil").doesNotContain("\u001b");
        assertThat(database.jdbc().sql("SELECT actor, detail FROM owner_audit WHERE operation = 'MILESTONE_RENAMED' ORDER BY id")
                .query().listOfRows())
                .extracting(row -> row.get("actor") + " " + row.get("detail"))
                .containsExactly("cli:" + USER + " milestone_id=ms-a old_name=\"" + longName + "\" new_name=\""
                        + "v".repeat(100) + "\"", "cli:" + USER + " milestone_id=ms-b old_name=\" 1.0\" new_name=\"1.0 (2)\"",
                        "cli:" + USER + " milestone_id=ms-d old_name=\" ev\u001b[2Jil\" new_name=\"ev[2Jil\"");

        RecordingOutput again = new RecordingOutput();
        assertThat(run(cli, again, "migrate").exitCode()).isZero();
        assertThat(again.info()).doesNotContain("ms-a").contains("up to date");
        assertThat(database.jdbc().sql("SELECT id FROM owner_audit WHERE operation = 'MILESTONE_RENAMED'")
                .query().listOfRows()).hasSize(3);
    }

    @Test
    @DisplayName("MSO-06 migrate numbers the milestones an upgrade left without an order (by name when the ledger holds no record of their creation), prints one line for the project, and a second migrate numbers nothing")
    void migrateNumbersTheMilestonesWithoutAnOrder(Cli cli) {
        assertThat(run(cli, new RecordingOutput(), "migrate").exitCode()).isZero();
        assertThat(run(cli, new RecordingOutput(), "project-add", "ordered", "ORD", "Upgraded milestones").exitCode())
                .isZero();
        database.jdbc().sql("INSERT INTO milestone (id, project_id, name, description, status, sort_order) VALUES "
                + "('ms-1', 'ordered', '1.0.10', NULL, 'ACTIVE', -1), ('ms-2', 'ordered', '1.0.9', NULL, 'CLOSED', -2), "
                + "('ms-3', 'ordered', '2.0', NULL, 'ARCHIVED', 0)").update();
        RecordingOutput output = new RecordingOutput();

        assertThat(run(cli, output, "migrate").exitCode()).isZero();

        assertThat(database.jdbc().sql("SELECT id, sort_order FROM milestone WHERE project_id = 'ordered' ORDER BY sort_order")
                .query().listOfRows())
                .extracting(row -> row.get("id") + "=" + row.get("sort_order"))
                .containsExactly("ms-2=1", "ms-1=2", "ms-3=3");
        assertThat(output.info()).contains("ordered").contains("3 milestone(s)").contains("0 by a record")
                .contains("3 without one");

        RecordingOutput again = new RecordingOutput();
        assertThat(run(cli, again, "migrate").exitCode()).isZero();
        assertThat(again.info()).doesNotContain("milestone(s)");
        assertThat(database.jdbc().sql("SELECT id, sort_order FROM milestone WHERE project_id = 'ordered' ORDER BY sort_order")
                .query().listOfRows())
                .extracting(row -> row.get("id") + "=" + row.get("sort_order"))
                .containsExactly("ms-2=1", "ms-1=2", "ms-3=3");
    }

    @Test
    @DisplayName("v17 migrate renumbers pre-v17 6-digit test case IDs via CLI end-to-end and a second migrate is a no-op")
    void migrateRenumbersPreV17TestCasesAndSecondRunIsNoOp(Cli cli) {
        assertThat(run(cli, new RecordingOutput(), "migrate").exitCode()).isZero();
        assertThat(run(cli, new RecordingOutput(), "project-add", "tcproj", "TCP", "Legacy TC Project").exitCode())
                .isZero();
        Timestamp ts = Timestamp.from(Instant.parse("2026-12-16T00:00:00Z"));
        String secHash = "a".repeat(64);
        database.jdbc().sql("INSERT INTO test_case (id, project_id, kind_code, kind_seq, case_no, title, purpose, "
                + "test_ref, test_ref_hash, test_ref_key, framework, source_path, prior_id, state, version, "
                + "created_by, created_at, updated_by, updated_at) VALUES "
                + "('TCP-TC-000001', 'tcproj', 'UNIT', 1, 1, 'TCP-TC-000001', 'CSRF check', "
                + "'org.veridger.CsrfSecurityTest#block()', ?, ?, 'junit5', 'src/test/CsrfSecurityTest.java', "
                + "'TCP-TC-000001', 'ACTIVE', 0, 'user:owner', ?, 'user:owner', ?), "
                + "('TCP-TC-000002', 'tcproj', 'MANUAL', 2, 2, 'TCP-TC-000002', 'Manual verify', "
                + "NULL, NULL, 'manual:TCP-TC-000002', NULL, NULL, 'TCP-TC-000002', 'ACTIVE', 0, "
                + "'user:owner', ?, 'user:owner', ?)")
                .params(secHash, secHash, ts, ts, ts, ts).update();
        database.jdbc().sql("INSERT INTO test_case_seq (project_id, kind_code, next_no) VALUES "
                + "('tcproj', 'UNIT', 1), ('tcproj', 'MANUAL', 2)").update();

        RecordingOutput first = new RecordingOutput();
        assertThat(run(cli, first, "migrate").exitCode()).isZero();
        assertThat(database.jdbc().sql("SELECT id, prior_id FROM test_case WHERE project_id = 'tcproj' ORDER BY case_no")
                .query().listOfRows())
                .extracting(row -> row.get("id") + "<-" + row.get("prior_id"))
                .containsExactly("TCP-TC-SEC-0001<-TCP-TC-000001", "TCP-TC-MANUAL-0001<-TCP-TC-000002");
        assertThat(database.jdbc().sql("SELECT kind_code, next_no FROM test_case_seq WHERE project_id = 'tcproj' ORDER BY kind_code")
                .query().listOfRows())
                .extracting(row -> row.get("kind_code") + "=" + row.get("next_no"))
                .containsExactly("MANUAL=1", "SEC=1", "UNIT=0");
        assertThat(first.info()).contains("TCP").contains("2");

        RecordingOutput second = new RecordingOutput();
        assertThat(run(cli, second, "migrate").exitCode()).isZero();
        assertThat(second.info()).doesNotContain("renumber").contains("up to date");
    }
}
