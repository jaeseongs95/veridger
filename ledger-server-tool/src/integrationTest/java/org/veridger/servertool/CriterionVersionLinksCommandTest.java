// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool;

import static org.assertj.core.api.Assertions.assertThat;
import static org.veridger.commandline.testing.ProgramStart.folderNeverMade;

import java.nio.file.Path;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.commandline.ErrorCode;
import org.veridger.commandline.ErrorKey;
import org.veridger.commandline.ExitStatus;
import org.veridger.commandline.testing.EnglishMessages;
import org.veridger.commandline.testing.OpenCli;
import org.veridger.commandline.testing.Outcome;
import org.veridger.commandline.testing.RecordingOutput;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;
import org.veridger.servertool.support.CliExtension;
import org.veridger.servertool.support.CliExtension.Cli;
import org.veridger.servertool.support.ScriptedSecretInput;
import org.veridger.servertool.support.SharedLedger;
import org.veridger.servertool.support.TestLedgerDatabase;

/**
 * CVL-20 to CVL-27: {@code criterion-version-links list|restore|discard} end to end through the real application against the
 * ledger history source on the PostgreSQL of the test PC (the ledger is a schema of the latest version).
 */
@VeridgerKind("INT")
@ExtendWith({ CliExtension.class, EnglishMessages.class })
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class CriterionVersionLinksCommandTest {

    private static final String USER = "alice";
    private static final Instant T0 = Instant.parse("2026-12-07T10:00:00Z");

    @TempDir
    Path tmp;

    /** One ledger with its projects, milestones and criteria for the tests, whose rows are put back after each. */
    private final SharedLedger ledger;
    /** The input of the open program: no line that runs there may ask for a password. */
    private static final ScriptedSecretInput NEVER = new ScriptedSecretInput("unused".toCharArray());
    /** The program for the lines that need no start of the application of their own. */
    private final OpenCli program;

    CriterionVersionLinksCommandTest(Cli cli) {
        TestLedgerDatabase migrated = TestLedgerDatabase.migrated();
        seedLedger(migrated.jdbc());
        ledger = new SharedLedger(migrated);
        program = cli(cli).open(folderNeverMade(), NEVER, new RecordingOutput(), "grants");
    }

    @AfterEach
    void putTheRowsBack() {
        ledger.reset();
    }

    @AfterAll
    void close() {
        program.close();
        ledger.close();
    }

    private static void seedLedger(JdbcClient jdbc) {
        jdbc.sql("""
                INSERT INTO project (id, code, title, next_issue_no, next_spec_no, next_task_no, version, created_by)
                VALUES ('p1', 'P1', 'P1', 0, 0, 0, 1, 'user:owner'), ('p2', 'P2', 'P2', 0, 0, 0, 1, 'user:owner')
                """).update();
        jdbc.sql("""
                INSERT INTO milestone (id, project_id, name, status, sort_order) VALUES
                  ('v-1', 'p1', '1.0', 'ACTIVE', 1), ('v-2', 'p1', '2.0.0', 'ACTIVE', 2), ('v-3', 'p1', '3.0', 'ACTIVE', 3),
                  ('w-9', 'p2', '9.0', 'ACTIVE', 1)
                """).update();
        jdbc.sql("""
                INSERT INTO milestone_criterion (id, id_key, project_id, milestone_id, code, criterion_text, state, version,
                                                 created_by)
                VALUES ('P1-C-1', 'P1-C-1', 'p1', 'v-1', 'G1', 'gate', 'UNKNOWN', 1, 'claude:a'),
                       ('P1-C-2', 'P1-C-2', 'p1', 'v-2', 'G2', 'gate', 'UNKNOWN', 1, 'claude:a'),
                       ('P2-C-1', 'P2-C-1', 'p2', 'w-9', 'G1', 'gate', 'UNKNOWN', 1, 'claude:a')
                """).update();
    }

    private Cli cli(Cli cli) {
        return cli.withDatabase(ledger.dataSource()).asProcessUser(USER);
    }

    private Outcome run(Cli cli, RecordingOutput output, String... args) {
        return cli.run(tmp.resolve("secrets"), null, output, args);
    }

    private void seedHistoryLinks() {
        history(9_000_001, "p1", "P1-C-1", "LINK", "{\"project_version\":[null,\"2.0\"],\"project_version_id\":[null,"
                + "\"v-2\"],\"criterion_version_link\":[null,\"keep\"]}");
        history(9_000_002, "p1", "P1-C-2", "LINK", "{\"project_version\":[null,\"3.0\"],\"project_version_id\":[null,"
                + "\"v-3\"],\"criterion_version_link\":[null,\"keep\"]}");
        history(9_000_003, "p1", "P1-C-1", "LINK", "{\"project_version\":[null,\"1.0\"]}");
        history(9_000_004, "p2", "P2-C-1", "LINK", "{\"project_version\":[null,\"1.0\"]}");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9689")
    @Test
    @DisplayName("CVL-20: list reads ledger history, shows every link with its milestone (matched by id after a rename and by name) and a summary, warns about 12.x history rows, and writes nothing")
    void listReadsHistoryAndWritesNothing(Cli cli) {
        seedHistoryLinks();
        RecordingOutput output = new RecordingOutput();
        long audit = ledger.jdbc().sql("SELECT COUNT(*) FROM owner_audit").query(Long.class).single();

        Outcome result = run(cli(cli), output, "criterion-version-links", "list");

        assertThat(result.failure()).isNull();
        assertThat(result.exitCode()).isZero();
        assertThat(output.info().lines().toList()).containsExactly(
                "own milestone (carried by the upgrade): project p1, criterion P1-C-1, version \"1.0\" (-) -> milestone "
                        + "\"1.0\" (v-1, same name); source history (12.x, may be incomplete)",
                "can be restored: project p1, criterion P1-C-1, version \"2.0\" (v-2) -> milestone \"2.0.0\" "
                        + "(v-2, same id); source history (kept at the upgrade)",
                "can be restored: project p1, criterion P1-C-2, version \"3.0\" (v-3) -> milestone \"3.0\" "
                        + "(v-3, same id); source history (kept at the upgrade)",
                "no matching milestone: project p2, criterion P2-C-1, version \"1.0\" (-) -> no milestone; source history "
                        + "(12.x, may be incomplete)",
                "Links: 4 (can be restored 2, restored already 0, own milestone 1, no matching milestone 1, "
                        + "criterion not in the ledger 0; recorded as given up 0).");
        assertThat(output.warnings()).singleElement().asString().contains("can be missing")
                .doesNotContain("--source=backup");
        assertThat(ledger.jdbc().sql("SELECT COUNT(*) FROM criterion_version_link").query(Long.class).single()).isZero();
        assertThat(ledger.jdbc().sql("SELECT COUNT(*) FROM owner_audit").query(Long.class).single()).isEqualTo(audit);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8953")
    @Test
    @DisplayName("CVL-21: restore --dry-run shows what restore would write and writes nothing without asking for a password; restore without --owner-account is refused (exit 2) before any password is asked for")
    void aDryRunWritesNothingAndRestoreNeedsTheOwnerAccount() {
        seedHistoryLinks();
        RecordingOutput output = new RecordingOutput();

        Outcome dry = program.run(output, "criterion-version-links", "restore", "--dry-run");

        assertThat(dry.failure()).isNull();
        assertThat(NEVER.reads()).isZero();
        assertThat(output.info()).contains(
                "would be restored: project p1, criterion P1-C-1, version \"2.0\" (v-2)",
                "no matching milestone: project p2, criterion P2-C-1",
                "Dry run: 2 link(s) would be restored. Nothing was written.");
        assertThat(ledger.jdbc().sql("SELECT COUNT(*) FROM criterion_version_link").query(Long.class).single()).isZero();

        Outcome refused = program.run(new RecordingOutput(), "criterion-version-links", "restore");

        assertThat(refused.exitCode()).isEqualTo(ExitStatus.USAGE.code());
        assertThat(refused.code()).contains(ServerErrorCode.OWNER_ACCOUNT_REQUIRED);
        assertThat(NEVER.reads()).isZero();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8954")
    @Test
    @DisplayName("CVL-22: restore --owner-account --stdin writes one archive row and one CRIT_LINK_RESTORED audit row of cli:<user> per restorable link from history, and a second run writes nothing")
    void restoreWritesTheArchiveOnceAndAuditsEachLink(Cli cli) {
        seedHistoryLinks();
        RecordingOutput output = new RecordingOutput();
        String input = "owner-line-not-used-by-the-test-pool\n";

        Outcome result = run(cli(cli).withStandardInput(input), output,
                "criterion-version-links", "restore", "--owner-account=ledger_owner", "--stdin");

        assertThat(result.failure()).isNull();
        assertThat(output.info()).contains(
                "restored: project p1, criterion P1-C-1, version \"2.0\" (v-2) -> milestone \"2.0.0\" (v-2, same id)",
                "Restored 2 link(s) into the archive and recorded each in the audit trail of the owner.");
        assertThat(ledger.jdbc().sql("SELECT project_id, criterion_id, version_name, version_id, milestone_id, source_kind, "
                + "history_id, restored_by FROM criterion_version_link ORDER BY criterion_id, version_name")
                .query().listOfRows())
                .extracting(row -> row.values().stream().map(String::valueOf).toList())
                .containsExactly(
                        List.of("p1", "P1-C-1", "2.0", "v-2", "v-2", "HISTORY_KEEP", "9000001", "cli:" + USER),
                        List.of("p1", "P1-C-2", "3.0", "v-3", "v-3", "HISTORY_KEEP", "9000002", "cli:" + USER));
        assertThat(ledger.jdbc().sql("SELECT actor, operation, subject FROM owner_audit WHERE operation = 'CRIT_LINK_RESTORED' "
                + "ORDER BY subject").query().listOfRows())
                .extracting(row -> row.values().stream().map(String::valueOf).toList())
                .containsExactly(List.of("cli:" + USER, "CRIT_LINK_RESTORED", "P1-C-1|2.0"),
                        List.of("cli:" + USER, "CRIT_LINK_RESTORED", "P1-C-2|3.0"));
        long audit = ledger.jdbc().sql("SELECT COUNT(*) FROM owner_audit").query(Long.class).single();

        RecordingOutput again = new RecordingOutput();
        Outcome second = run(cli(cli).withStandardInput(input), again,
                "criterion-version-links", "restore", "--owner-account=ledger_owner", "--stdin");

        assertThat(second.failure()).isNull();
        assertThat(again.info()).contains("restored already: project p1, criterion P1-C-1",
                "Restored 0 link(s) into the archive");
        assertThat(ledger.jdbc().sql("SELECT COUNT(*) FROM criterion_version_link").query(Long.class).single()).isEqualTo(2);
        assertThat(ledger.jdbc().sql("SELECT COUNT(*) FROM owner_audit").query(Long.class).single()).isEqualTo(audit);
    }

    private void history(long id, String project, String criterion, String op, String changes) {
        ledger.jdbc().sql("INSERT INTO history (id, occurred_at, author_id, login, actor_assurance, entity, entity_id, op, "
                + "changes, reason, operation_key, project_id) VALUES (?, ?, 'user:owner', 'ledger_admin', 'DECLARED', "
                + "'CRITERION', ?, ?, ?, 'seed reason', ?, ?)")
                .params(id, Timestamp.from(T0), criterion, op, changes, "k" + id, project).update();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8955")
    @Test
    @DisplayName("CVL-23: discard from the history source records each link that is not restored as given up (one CRIT_LINK_DISCARDED row each), warns that 12.x history rows can miss links, changes no archive row, and a second run records nothing; --dry-run of discard writes nothing; a project filter reads one project")
    void discardFromTheHistoryRecordsEachLinkOnce() {
        history(9_000_001, "p1", "P1-C-1", "LINK", "{\"project_version\":[null,\"2.0\"]}");
        history(9_000_002, "p1", "P1-C-2", "LINK", "{\"project_version\":[null,\"3.0\"],\"project_version_id\":[null,"
                + "\"v-3\"],\"criterion_version_link\":[null,\"keep\"]}");
        history(9_000_003, "p1", "P1-C-1", "LINK", "{\"project_version\":[null,\"1.0\"]}");
        history(9_000_004, "p2", "P2-C-1", "LINK", "{\"project_version\":[null,\"1.0\"]}");
        RecordingOutput dry = new RecordingOutput();

        Outcome dryRun = program.run(dry, "criterion-version-links", "discard", "--project=p1", "--dry-run");

        assertThat(dryRun.failure()).isNull();
        assertThat(dry.info().lines().toList()).containsExactly(
                "own milestone (carried by the upgrade): project p1, criterion P1-C-1, version \"1.0\" (-) -> milestone "
                        + "\"1.0\" (v-1, same name); source history (12.x, may be incomplete)",
                "would be recorded as given up: project p1, criterion P1-C-1, version \"2.0\" (-) -> no milestone; "
                        + "source history (12.x, may be incomplete)",
                "would be recorded as given up: project p1, criterion P1-C-2, version \"3.0\" (v-3) -> milestone \"3.0\" "
                        + "(v-3, same id); source history (kept at the upgrade)",
                "Links: 3 (can be restored 1, restored already 0, own milestone 1, no matching milestone 1, criterion not "
                        + "in the ledger 0; recorded as given up 0).",
                "Dry run: 2 link(s) would be recorded as given up. Nothing was written.");
        assertThat(dry.warnings()).singleElement().asString().contains("can be missing")
                .doesNotContain("--source=backup");
        assertThat(ledger.jdbc().sql("SELECT COUNT(*) FROM owner_audit WHERE operation = 'CRIT_LINK_DISCARDED'")
                .query(Long.class).single()).isZero();

        RecordingOutput output = new RecordingOutput();
        Outcome result = program.run(output, "criterion-version-links", "discard");

        assertThat(result.failure()).isNull();
        assertThat(output.info()).contains("recorded as given up: project p2, criterion P2-C-1",
                "Recorded 3 link(s) as given up in the audit trail of the owner. Nothing else was changed.");
        assertThat(ledger.jdbc().sql("SELECT subject FROM owner_audit WHERE operation = 'CRIT_LINK_DISCARDED' ORDER BY subject")
                .query().listOfRows())
                .extracting(row -> row.get("subject")).containsExactly("P1-C-1|2.0", "P1-C-2|3.0", "P2-C-1|1.0");
        assertThat(ledger.jdbc().sql("SELECT COUNT(*) FROM criterion_version_link").query(Long.class).single()).isZero();

        RecordingOutput again = new RecordingOutput();
        program.run(again, "criterion-version-links", "discard");
        assertThat(again.info()).contains(", recorded as given up", "Recorded 0 link(s) as given up");
        assertThat(ledger.jdbc().sql("SELECT COUNT(*) FROM owner_audit WHERE operation = 'CRIT_LINK_DISCARDED'")
                .query(Long.class).single()).isEqualTo(3);

        RecordingOutput listed = new RecordingOutput();
        program.run(listed, "criterion-version-links", "list", "--project=p2");
        assertThat(listed.info().lines().toList()).containsExactly(
                "no matching milestone: project p2, criterion P2-C-1, version \"1.0\" (-) -> no milestone; source history "
                        + "(12.x, may be incomplete), recorded as given up",
                "Links: 1 (can be restored 0, restored already 0, own milestone 0, no matching milestone 1, criterion not "
                        + "in the ledger 0; recorded as given up 1).");
    }

    static Stream<Arguments> usageRefusals() {
        return Stream.of(
                Arguments.of(new String[] { "criterion-version-links" }, ErrorCode.MISSING_ARGUMENT),
                Arguments.of(new String[] { "criterion-version-links", "list", "extra" }, ErrorCode.TOO_MANY_ARGUMENTS),
                Arguments.of(new String[] { "criterion-version-links", "move" }, ErrorCode.INVALID_OPTION_VALUE),
                Arguments.of(new String[] { "criterion-version-links", "list", "--source=backup" },
                        ErrorCode.UNKNOWN_OPTION),
                Arguments.of(new String[] { "criterion-version-links", "list", "--source=history" },
                        ErrorCode.UNKNOWN_OPTION),
                Arguments.of(new String[] { "criterion-version-links", "list", "--backup-url=jdbc:postgresql://h/db" },
                        ErrorCode.UNKNOWN_OPTION),
                Arguments.of(new String[] { "criterion-version-links", "list", "--backup-account=a" },
                        ErrorCode.UNKNOWN_OPTION),
                Arguments.of(new String[] { "criterion-version-links", "list", "--backup-schema=s" },
                        ErrorCode.UNKNOWN_OPTION),
                Arguments.of(new String[] { "criterion-version-links", "list", "--dry-run" }, ErrorCode.INVALID_OPTION_VALUE),
                Arguments.of(new String[] { "criterion-version-links", "list", "--stdin" }, ErrorCode.INVALID_OPTION_VALUE),
                Arguments.of(new String[] { "criterion-version-links", "list", "--project" }, ErrorCode.MISSING_OPTION_VALUE),
                Arguments.of(new String[] { "criterion-version-links", "list", "--app-account=a" }, ErrorCode.UNKNOWN_OPTION));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8956")
    @ParameterizedTest
    @MethodSource("usageRefusals")
    @DisplayName("CVL-25: a wrong command line is refused (exit 2) before any password is asked for and before anything is read or written")
    void usageRefusals(String[] line, ErrorKey code, Cli cli) {
        // --stdin is read by the start of the application too
        Outcome result = List.of(line).contains("--stdin")
                ? cli(cli).run(tmp.resolve("secrets"), NEVER, new RecordingOutput(), line)
                : program.run(new RecordingOutput(), line);

        assertThat(result.exitCode()).isEqualTo(ExitStatus.USAGE.code());
        assertThat(result.code()).contains(code);
        assertThat(NEVER.reads()).isZero();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8957")
    @Test
    @DisplayName("CVL-26: list without links prints the summary of none and no warning; links of the upgrade decision keep alone give no warning (with the owner account on standard input); a criterion id with a control character is printed with ? in its place")
    void noLinksAndControlCharacters(Cli cli) {
        RecordingOutput none = new RecordingOutput();
        // a ledger whose settings do not require a UTC session is checked without that check
        assertThat(run(cli(cli), none, "criterion-version-links", "list", "--ledger.schema.require-utc=false").failure())
                .isNull();
        assertThat(none.info()).isEqualTo("Links: 0 (can be restored 0, restored already 0, own milestone 0, no matching "
                + "milestone 0, criterion not in the ledger 0; recorded as given up 0).");
        assertThat(none.warnings()).isEmpty();

        history(9_100_000, "p2", "P2-C-1", "LINK", "{\"project_version\":[null,\"1.0\"],\"project_version_id\":[null,"
                + "\"w-1\"],\"criterion_version_link\":[null,\"keep\"]}");
        RecordingOutput kept = new RecordingOutput();
        Outcome keptOnly = run(cli(cli).withStandardInput("owner-line\n"), kept, "criterion-version-links", "discard",
                "--project=p2", "--dry-run", "--owner-account=ledger_owner", "--stdin");
        assertThat(keptOnly.failure()).isNull();
        assertThat(kept.warnings()).isEmpty();
        assertThat(kept.info()).contains("source history (kept at the upgrade)");

        history(9_100_001, "p1", "P1-C-\u001b[2J", "LINK", "{\"project_version\":[null,\"2.0\\u0007\"]}");
        RecordingOutput output = new RecordingOutput();
        program.run(output, "criterion-version-links", "list");
        assertThat(output.info()).contains("criterion not in the ledger: project p1, criterion P1-C-?[2J, version \"2.0?\"")
                .doesNotContain("\u001b").doesNotContain("\u0007");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9690")
    @Test
    @DisplayName("CVL-27: a history row whose changes cannot be read ends discard with LEDGER_REFUSED INTEGRITY_VIOLATION (exit 1), the history row named in the failure, and records nothing: the 2.0 link that the damaged UNLINK row may have undone is not recorded as given up")
    void aDamagedHistoryRowEndsTheCommandAndWritesNothing() {
        history(9_200_001, "p1", "P1-C-1", "LINK", "{\"project_version\":[null,\"2.0\"]}");
        history(9_200_002, "p1", "P1-C-1", "UNLINK", "{\"project_version\":[\"2.0\",");

        Outcome result = program.run(new RecordingOutput(), "criterion-version-links", "discard");

        assertThat(result.exitCode()).isEqualTo(ExitStatus.FAILURE.code());
        assertThat(result.code()).contains(ServerErrorCode.LEDGER_REFUSED);
        assertThat(result.refusal().orElseThrow().arguments()).containsExactly(InfrastructureCode.INTEGRITY_VIOLATION.token());
        assertThat(damage(result).args()).singleElement().asString().endsWith("history row 9200002");
        assertThat(ledger.jdbc().sql("SELECT COUNT(*) FROM owner_audit WHERE operation = 'CRIT_LINK_DISCARDED'")
                .query(Long.class).single()).isZero();
        assertThat(ledger.jdbc().sql("SELECT COUNT(*) FROM criterion_version_link").query(Long.class).single()).isZero();
    }

    /** The refusal of the ledger behind the command's failure. */
    private static InfrastructureException damage(Outcome result) {
        for (Throwable cause = result.failure(); cause != null; cause = cause.getCause()) {
            if (cause instanceof InfrastructureException damaged) {
                return damaged;
            }
        }
        throw new AssertionError("no InfrastructureException behind " + result.failure());
    }
}
