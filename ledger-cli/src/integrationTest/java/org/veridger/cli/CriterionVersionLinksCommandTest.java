// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.veridger.cli.support.CliExtension;
import org.veridger.cli.support.CliExtension.Cli;
import org.veridger.cli.support.CliExtension.Outcome;
import org.veridger.cli.support.EnglishMessages;
import org.veridger.cli.support.RecordingOutput;
import org.veridger.cli.support.ScriptedSecretInput;
import org.veridger.cli.support.TestLedgerDatabase;
import org.veridger.database.schema.MigrationFile;
import org.veridger.database.schema.SchemaProperties;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;
import org.veridger.testing.database.TestDatabase;
import org.veridger.testing.database.TestSchema;
import org.veridger.testing.database.TestSchemaServices;

/**
 * CVL-20 .. CVL-27: {@code criterion-version-links list|restore|discard} end to end through the real application, on the
 * PostgreSQL of the test PC: the ledger is a schema of the latest version, and the copy of the database from before the upgrade
 * a second schema of version V31 that the command reads over the registered driver with the password from standard input or
 * the hidden prompt.
 */
@ExtendWith({ CliExtension.class, EnglishMessages.class })
class CriterionVersionLinksCommandTest {

    private static final String USER = "alice";
    private static final Instant T0 = Instant.parse("2026-12-07T10:00:00Z");

    @TempDir
    Path tmp;

    private TestLedgerDatabase ledger;
    private TestSchema backup;

    @BeforeEach
    void databases() throws IOException {
        ledger = TestLedgerDatabase.migrated();
        seedLedger();
        backup = TestDatabase.shared().newSchema();
        Path files = Files.createDirectories(tmp.resolve("v31"));
        for (MigrationFile file : MigrationFile.load(new PathMatchingResourcePatternResolver(),
                SchemaProperties.DEFAULT_LOCATION)) {
            if (file.version() <= 31) {
                Files.writeString(files.resolve(file.fileName()), file.text(), StandardCharsets.UTF_8);
            }
        }
        TestSchemaServices.migrator(backup.dataSource(), new SchemaProperties(files.toUri().toString(), true, backup.name()),
                Clock.fixed(T0, ZoneOffset.UTC)).migrate();
        seedBackup(JdbcClient.create(backup.dataSource()));
    }

    @AfterEach
    void close() {
        backup.close();
        ledger.close();
    }

    private void seedLedger() {
        ledger.update("""
                INSERT INTO project (id, code, title, next_issue_no, next_spec_no, next_task_no, version, created_by)
                VALUES ('p1', 'P1', 'P1', 0, 0, 0, 1, 'user:owner'), ('p2', 'P2', 'P2', 0, 0, 0, 1, 'user:owner')
                """);
        ledger.update("""
                INSERT INTO milestone (id, project_id, name, status, sort_order) VALUES
                  ('v-1', 'p1', '1.0', 'ACTIVE', 1), ('v-2', 'p1', '2.0.0', 'ACTIVE', 2), ('v-3', 'p1', '3.0', 'ACTIVE', 3),
                  ('w-9', 'p2', '9.0', 'ACTIVE', 1)
                """);
        ledger.update("""
                INSERT INTO milestone_criterion (id, id_key, project_id, milestone_id, code, criterion_text, state, version,
                                                 created_by)
                VALUES ('P1-C-1', 'P1-C-1', 'p1', 'v-1', 'G1', 'gate', 'UNKNOWN', 1, 'claude:a'),
                       ('P1-C-2', 'P1-C-2', 'p1', 'v-2', 'G2', 'gate', 'UNKNOWN', 1, 'claude:a'),
                       ('P2-C-1', 'P2-C-1', 'p2', 'w-9', 'G1', 'gate', 'UNKNOWN', 1, 'claude:a')
                """);
    }

    private static void seedBackup(JdbcClient jdbc) {
        jdbc.sql("""
                INSERT INTO project (id, code, title, display_name, next_issue_no, version, created_by)
                VALUES ('p1', 'P1', 'p1', 'p1', 0, 1, 'user:owner'), ('p2', 'P2', 'p2', 'p2', 0, 1, 'user:owner')
                """).update();
        jdbc.sql("""
                INSERT INTO project_version (project_id, id, name) VALUES
                  ('p1', 'v-1', '1.0'), ('p1', 'v-2', '2.0'), ('p1', 'v-3', '3.0'), ('p1', 'v-3', '3.0-rc'),
                  ('p2', 'w-1', '1.0'), ('p2', 'w-9', '9.0')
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
                  ('p1', 'v-2', 'criterion', 'P1-C-1'), ('p1', 'v-1', 'criterion', 'P1-C-1'),
                  ('p1', 'v-3', 'criterion', 'P1-C-2'), ('p2', 'w-1', 'criterion', 'P2-C-1')
                """).update();
    }

    private static String password() {
        return TestDatabase.shared().settings().ownerPassword().orElseThrow();
    }

    private String[] backupArguments(String action, String... more) {
        TestDatabase database = TestDatabase.shared();
        return Stream.concat(Stream.of("criterion-version-links", action, "--source=backup",
                "--backup-url=" + database.settings().url(), "--backup-account=" + database.settings().user(),
                "--backup-schema=" + backup.name()), Stream.of(more)).toArray(String[]::new);
    }

    private Cli cli(Cli cli) {
        return cli.withDatabase(ledger.dataSource()).asProcessUser(USER);
    }

    private Outcome run(Cli cli, RecordingOutput output, String... args) {
        return cli.run(tmp.resolve("secrets"), null, output, args);
    }

    private long count(String sql) {
        return ((Number) ledger.rows(sql).getFirst().values().iterator().next()).longValue();
    }

    private static final List<String> BACKUP_LINES = List.of(
            "can be restored: project p1, criterion P1-C-1, version \"2.0\" (v-2) -> milestone \"2.0.0\" (v-2, same id); "
                    + "source backup",
            "can be restored: project p1, criterion P1-C-2, version \"3.0\" (v-3) -> milestone \"3.0\" (v-3, same id); "
                    + "source backup",
            "can be restored: project p1, criterion P1-C-2, version \"3.0-rc\" (v-3) -> milestone \"3.0\" (v-3, same id); "
                    + "source backup",
            "no matching milestone: project p2, criterion P2-C-1, version \"1.0\" (w-1) -> no milestone; source backup");

    @Test
    @DisplayName("CVL-20: list --source=backup reads the copy with the password from standard input and shows every link with its milestone (matched by id after a rename, one line per name of a version id) and a summary; it writes nothing to the ledger and prints no password")
    void listReadsTheCopyAndWritesNothing(Cli cli) {
        RecordingOutput output = new RecordingOutput();
        long audit = count("SELECT COUNT(*) FROM owner_audit");

        Outcome result = run(cli(cli).withStandardInput(password() + "\n"), output, backupArguments("list", "--stdin"));

        assertThat(result.failure()).isNull();
        assertThat(result.exitCode()).isZero();
        assertThat(output.info().lines().toList()).containsExactlyElementsOf(Stream.concat(BACKUP_LINES.stream(),
                Stream.of("Links: 4 (can be restored 3, restored already 0, own milestone 0, no matching milestone 1, "
                        + "criterion not in the ledger 0; recorded as given up 0).")).toList());
        assertThat(output.warnings()).isEmpty();
        assertThat(output.info()).doesNotContain(password());
        assertThat(count("SELECT COUNT(*) FROM criterion_version_link")).isZero();
        assertThat(count("SELECT COUNT(*) FROM owner_audit")).isEqualTo(audit);
    }

    @Test
    @DisplayName("CVL-21: restore --dry-run with the password typed at the hidden prompt shows what restore would write and writes nothing; restore without --owner-account is refused (exit 2) before any password is asked for")
    void aDryRunWritesNothingAndRestoreNeedsTheOwnerAccount(Cli cli) {
        RecordingOutput output = new RecordingOutput();
        ScriptedSecretInput typed = new ScriptedSecretInput(password().toCharArray());

        Outcome dry = cli(cli).run(tmp.resolve("secrets"), typed, output, backupArguments("restore", "--dry-run"));

        assertThat(dry.failure()).isNull();
        assertThat(typed.reads()).isEqualTo(1);
        assertThat(typed.lastPrompt()).contains(TestDatabase.shared().settings().user()).contains("not stored");
        assertThat(output.info()).contains(
                "would be restored: project p1, criterion P1-C-1, version \"2.0\" (v-2)",
                "no matching milestone: project p2, criterion P2-C-1",
                "Dry run: 3 link(s) would be restored. Nothing was written.");
        assertThat(count("SELECT COUNT(*) FROM criterion_version_link")).isZero();

        ScriptedSecretInput never = new ScriptedSecretInput(password().toCharArray());
        Outcome refused = cli(cli).run(tmp.resolve("secrets"), never, new RecordingOutput(), backupArguments("restore"));

        assertThat(refused.exitCode()).isEqualTo(ExitStatus.USAGE.code());
        assertThat(refused.code()).contains(ErrorCode.OWNER_ACCOUNT_REQUIRED);
        assertThat(never.reads()).isZero();
    }

    @Test
    @DisplayName("CVL-22: restore --owner-account --stdin takes the owner password from the first line and the backup password from the second, writes one archive row and one CRIT_LINK_RESTORED audit row of cli:<user> per restorable link, and a second run writes nothing")
    void restoreWritesTheArchiveOnceAndAuditsEachLink(Cli cli) {
        RecordingOutput output = new RecordingOutput();
        String input = "owner-line-not-used-by-the-test-pool\n" + password() + "\n";

        Outcome result = run(cli(cli).withStandardInput(input), output,
                backupArguments("restore", "--owner-account=ledger_owner", "--stdin"));

        assertThat(result.failure()).isNull();
        assertThat(output.info()).contains(
                "restored: project p1, criterion P1-C-1, version \"2.0\" (v-2) -> milestone \"2.0.0\" (v-2, same id)",
                "Restored 3 link(s) into the archive and recorded each in the audit trail of the owner.");
        assertThat(ledger.rows("SELECT project_id, criterion_id, version_name, version_id, milestone_id, source_kind, "
                + "history_id, restored_by FROM criterion_version_link ORDER BY criterion_id, version_name"))
                .extracting(row -> row.values().stream().map(String::valueOf).toList())
                .containsExactly(
                        List.of("p1", "P1-C-1", "2.0", "v-2", "v-2", "BACKUP", "null", "cli:" + USER),
                        List.of("p1", "P1-C-2", "3.0", "v-3", "v-3", "BACKUP", "null", "cli:" + USER),
                        List.of("p1", "P1-C-2", "3.0-rc", "v-3", "v-3", "BACKUP", "null", "cli:" + USER));
        assertThat(ledger.rows("SELECT actor, operation, subject FROM owner_audit WHERE operation = 'CRIT_LINK_RESTORED' "
                + "ORDER BY subject")).extracting(row -> row.values().stream().map(String::valueOf).toList())
                .containsExactly(List.of("cli:" + USER, "CRIT_LINK_RESTORED", "P1-C-1|2.0"),
                        List.of("cli:" + USER, "CRIT_LINK_RESTORED", "P1-C-2|3.0"),
                        List.of("cli:" + USER, "CRIT_LINK_RESTORED", "P1-C-2|3.0-rc"));
        long audit = count("SELECT COUNT(*) FROM owner_audit");

        RecordingOutput again = new RecordingOutput();
        Outcome second = run(cli(cli).withStandardInput(input), again,
                backupArguments("restore", "--owner-account=ledger_owner", "--stdin"));

        assertThat(second.failure()).isNull();
        assertThat(again.info()).contains("restored already: project p1, criterion P1-C-1",
                "Restored 0 link(s) into the archive");
        assertThat(count("SELECT COUNT(*) FROM criterion_version_link")).isEqualTo(3);
        assertThat(count("SELECT COUNT(*) FROM owner_audit")).isEqualTo(audit);
    }

    private void history(long id, String project, String criterion, String op, String changes) {
        ledger.update("INSERT INTO history (id, occurred_at, author_id, login, actor_assurance, entity, entity_id, op, "
                + "changes, reason, operation_key, project_id) VALUES (?, ?, 'user:owner', 'ledger_admin', 'DECLARED', "
                + "'CRITERION', ?, ?, ?, 'seed reason', ?, ?)", id, Timestamp.from(T0), criterion, op, changes, "k" + id,
                project);
    }

    @Test
    @DisplayName("CVL-23: discard from the history source records each link that is not restored as given up (one CRIT_LINK_DISCARDED row each), warns that 12.x history rows can miss links, changes no archive row, and a second run records nothing; --dry-run of discard writes nothing; a project filter reads one project")
    void discardFromTheHistoryRecordsEachLinkOnce(Cli cli) {
        history(9_000_001, "p1", "P1-C-1", "LINK", "{\"project_version\":[null,\"2.0\"]}");
        history(9_000_002, "p1", "P1-C-2", "LINK", "{\"project_version\":[null,\"3.0\"],\"project_version_id\":[null,"
                + "\"v-3\"],\"criterion_version_link\":[null,\"keep\"]}");
        history(9_000_003, "p1", "P1-C-1", "LINK", "{\"project_version\":[null,\"1.0\"]}");
        history(9_000_004, "p2", "P2-C-1", "LINK", "{\"project_version\":[null,\"1.0\"]}");
        RecordingOutput dry = new RecordingOutput();

        Outcome dryRun = run(cli(cli), dry, "criterion-version-links", "discard", "--project=p1", "--dry-run");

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
        assertThat(dry.warnings()).singleElement().asString().contains("can be missing", "--source=backup");
        assertThat(count("SELECT COUNT(*) FROM owner_audit WHERE operation = 'CRIT_LINK_DISCARDED'")).isZero();

        RecordingOutput output = new RecordingOutput();
        Outcome result = run(cli(cli), output, "criterion-version-links", "discard");

        assertThat(result.failure()).isNull();
        assertThat(output.info()).contains("recorded as given up: project p2, criterion P2-C-1",
                "Recorded 3 link(s) as given up in the audit trail of the owner. Nothing else was changed.");
        assertThat(ledger.rows("SELECT subject FROM owner_audit WHERE operation = 'CRIT_LINK_DISCARDED' ORDER BY subject"))
                .extracting(row -> row.get("subject")).containsExactly("P1-C-1|2.0", "P1-C-2|3.0", "P2-C-1|1.0");
        assertThat(count("SELECT COUNT(*) FROM criterion_version_link")).isZero();

        RecordingOutput again = new RecordingOutput();
        run(cli(cli), again, "criterion-version-links", "discard");
        assertThat(again.info()).contains(", recorded as given up", "Recorded 0 link(s) as given up");
        assertThat(count("SELECT COUNT(*) FROM owner_audit WHERE operation = 'CRIT_LINK_DISCARDED'")).isEqualTo(3);

        RecordingOutput listed = new RecordingOutput();
        run(cli(cli), listed, "criterion-version-links", "list", "--project=p2");
        assertThat(listed.info().lines().toList()).containsExactly(
                "no matching milestone: project p2, criterion P2-C-1, version \"1.0\" (-) -> no milestone; source history "
                        + "(12.x, may be incomplete), recorded as given up",
                "Links: 1 (can be restored 0, restored already 0, own milestone 0, no matching milestone 1, criterion not "
                        + "in the ledger 0; recorded as given up 1).");
    }

    @Test
    @DisplayName("CVL-24: a copy past the upgrade is refused with BACKUP_AFTER_UPGRADE and its schema version (exit 1); a wrong password is BACKUP_UNREADABLE whose message holds the URL and neither password; an empty password or a closed standard input is EMPTY_SECRET; nothing is written")
    void aCopyThatCannotServeIsRefused(Cli cli) {
        TestDatabase database = TestDatabase.shared();
        // without --backup-schema the copy is read in the schema of the ledger's settings: here the ledger itself
        String[] after = { "criterion-version-links", "list", "--source=backup", "--backup-url=" + ledger.url(),
                "--backup-account=" + database.settings().user(), "--ledger.schema.name=" + ledger.schemaName(), "--stdin" };

        Outcome upgraded = run(cli(cli).withStandardInput(password() + "\n"), new RecordingOutput(), after);

        assertThat(upgraded.exitCode()).isEqualTo(ExitStatus.FAILURE.code());
        assertThat(upgraded.code()).contains(ErrorCode.BACKUP_AFTER_UPGRADE);
        int latestVersion = MigrationFile
                .load(new PathMatchingResourcePatternResolver(), SchemaProperties.DEFAULT_LOCATION)
                .getLast().version();
        assertThat(upgraded.refusal().orElseThrow().arguments()).containsExactly(String.valueOf(latestVersion));

        Outcome wrong = run(cli(cli).withStandardInput("wrong-password-value\n"), new RecordingOutput(),
                backupArguments("list", "--stdin"));

        assertThat(wrong.exitCode()).isEqualTo(ExitStatus.FAILURE.code());
        assertThat(wrong.code()).contains(ErrorCode.BACKUP_UNREADABLE);
        assertThat(String.join(" ", wrong.refusal().orElseThrow().arguments())).contains(database.settings().url())
                .doesNotContain("wrong-password-value").doesNotContain(password());

        Outcome empty = run(cli(cli).withStandardInput("\n"), new RecordingOutput(), backupArguments("list", "--stdin"));
        assertThat(empty.code()).contains(ErrorCode.EMPTY_SECRET);
        Outcome closed = run(cli(cli).withStandardInput(""), new RecordingOutput(), backupArguments("list", "--stdin"));
        assertThat(closed.code()).contains(ErrorCode.EMPTY_SECRET);
        assertThat(count("SELECT COUNT(*) FROM criterion_version_link")).isZero();
    }

    static Stream<Arguments> usageRefusals() {
        return Stream.of(
                Arguments.of(new String[] { "criterion-version-links" }, ErrorCode.MISSING_ARGUMENT),
                Arguments.of(new String[] { "criterion-version-links", "list", "extra" }, ErrorCode.TOO_MANY_ARGUMENTS),
                Arguments.of(new String[] { "criterion-version-links", "move" }, ErrorCode.INVALID_OPTION_VALUE),
                Arguments.of(new String[] { "criterion-version-links", "list", "--source=file" },
                        ErrorCode.INVALID_OPTION_VALUE),
                Arguments.of(new String[] { "criterion-version-links", "list", "--backup-url=jdbc:postgresql://h/db" },
                        ErrorCode.INVALID_OPTION_VALUE),
                Arguments.of(new String[] { "criterion-version-links", "list", "--backup-account=a" },
                        ErrorCode.INVALID_OPTION_VALUE),
                Arguments.of(new String[] { "criterion-version-links", "list", "--backup-schema=s" },
                        ErrorCode.INVALID_OPTION_VALUE),
                Arguments.of(new String[] { "criterion-version-links", "list", "--source=backup",
                        "--backup-account=a" }, ErrorCode.MISSING_ARGUMENT),
                Arguments.of(new String[] { "criterion-version-links", "list", "--source=backup",
                        "--backup-url=jdbc:postgresql://h/db" }, ErrorCode.MISSING_ARGUMENT),
                Arguments.of(new String[] { "criterion-version-links", "list", "--source=backup",
                        "--backup-url=jdbc:postgresql://h/db", "--backup-account=a", "--backup-schema=Bad-Name" },
                        ErrorCode.INVALID_OPTION_VALUE),
                Arguments.of(new String[] { "criterion-version-links", "list", "--source=backup",
                        "--backup-url=jdbc:postgresql://h/db?password=typed-here", "--backup-account=a" },
                        ErrorCode.SECRET_ON_COMMAND_LINE),
                Arguments.of(new String[] { "criterion-version-links", "list", "--dry-run" }, ErrorCode.INVALID_OPTION_VALUE),
                Arguments.of(new String[] { "criterion-version-links", "list", "--stdin" }, ErrorCode.INVALID_OPTION_VALUE),
                Arguments.of(new String[] { "criterion-version-links", "list", "--project" }, ErrorCode.MISSING_OPTION_VALUE),
                Arguments.of(new String[] { "criterion-version-links", "list", "--app-account=a" }, ErrorCode.UNKNOWN_OPTION));
    }

    @ParameterizedTest
    @MethodSource("usageRefusals")
    @DisplayName("CVL-25: a wrong command line is refused (exit 2) before any password is asked for and before anything is read or written")
    void usageRefusals(String[] line, ErrorCode code, Cli cli) {
        ScriptedSecretInput never = new ScriptedSecretInput("x".toCharArray());

        Outcome result = cli(cli).run(tmp.resolve("secrets"), never, new RecordingOutput(), line);

        assertThat(result.exitCode()).isEqualTo(ExitStatus.USAGE.code());
        assertThat(result.code()).contains(code);
        assertThat(never.reads()).isZero();
    }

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
        run(cli(cli), output, "criterion-version-links", "list");
        assertThat(output.info()).contains("criterion not in the ledger: project p1, criterion P1-C-?[2J, version \"2.0?\"")
                .doesNotContain("\u001b").doesNotContain("\u0007");
    }

    @Test
    @DisplayName("CVL-27: a history row whose changes cannot be read ends discard with LEDGER_REFUSED INTEGRITY_VIOLATION (exit 1), the history row named in the failure, and records nothing: the 2.0 link that the damaged UNLINK row may have undone is not recorded as given up")
    void aDamagedHistoryRowEndsTheCommandAndWritesNothing(Cli cli) {
        history(9_200_001, "p1", "P1-C-1", "LINK", "{\"project_version\":[null,\"2.0\"]}");
        history(9_200_002, "p1", "P1-C-1", "UNLINK", "{\"project_version\":[\"2.0\",");

        Outcome result = run(cli(cli), new RecordingOutput(), "criterion-version-links", "discard");

        assertThat(result.exitCode()).isEqualTo(ExitStatus.FAILURE.code());
        assertThat(result.code()).contains(ErrorCode.LEDGER_REFUSED);
        assertThat(result.refusal().orElseThrow().arguments()).containsExactly(InfrastructureCode.INTEGRITY_VIOLATION.token());
        assertThat(damage(result).args()).singleElement().asString().endsWith("history row 9200002");
        assertThat(count("SELECT COUNT(*) FROM owner_audit WHERE operation = 'CRIT_LINK_DISCARDED'")).isZero();
        assertThat(count("SELECT COUNT(*) FROM criterion_version_link")).isZero();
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
