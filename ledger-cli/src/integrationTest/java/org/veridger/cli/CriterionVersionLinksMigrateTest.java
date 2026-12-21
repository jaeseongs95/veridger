// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.veridger.cli.support.CliExtension;
import org.veridger.cli.support.CliExtension.Cli;
import org.veridger.cli.support.CliExtension.Outcome;
import org.veridger.cli.support.EnglishMessages;
import org.veridger.cli.support.RecordingOutput;
import org.veridger.cli.support.TestLedgerDatabase;
import org.veridger.database.repository.CriterionVersionLinkRepository.Decision;
import org.veridger.database.schema.MigrationFile;
import org.veridger.database.schema.SchemaProperties;
import org.veridger.testing.database.TestSchemaServices;

/**
 * The decision of 14.2.2 on the links of 12.x release criteria to a version other than their own milestone
 * ({@code migrate --criterion-version-links=discard|keep} of 14.2.2) is not an option of this release: a database that still
 * needs it is below the schema version this release upgrades from and holds ledger data, so the upgrade path refuses it before
 * anything is changed, and the operator runs the migrate of 14.2.2 first, where the decision is made. The database is a schema
 * of its own in the PostgreSQL of the test PC, brought to V31 with the shipped files.
 */
@ExtendWith({ CliExtension.class, EnglishMessages.class })
class CriterionVersionLinksMigrateTest {

    private static final String OPTION = "--criterion-version-links";
    /** The first line of standard input with {@code --stdin}: the owner password, which the pool of the tests does not use. */
    private static final String OWNER_LINE = "owner-line-not-used-by-the-test-pool\n";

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
                .asProcessUser("alice").run(tmp.resolve("secrets"), null, output, args);
    }

    /** The shipped schema files up to {@code last}, applied by the migrator of the tests. */
    private void migrateUpTo(int last) throws IOException {
        migrateUpTo(last, Decision.NONE);
    }

    /**
     * The same with the decision on the criterion links, as the {@code migrate} of 14.2.2 makes it: files up to {@code V35}
     * are what that release applies, and the migrator carries out the decision in the attempt of {@code V32} with the writer of
     * that release ({@code CriterionVersionLinkRepository}).
     */
    private void migrateUpTo(int last, Decision decision) throws IOException {
        Path dir = Files.createDirectories(tmp.resolve("v" + last));
        for (MigrationFile file : MigrationFile.load(new PathMatchingResourcePatternResolver(), SchemaProperties.DEFAULT_LOCATION)) {
            if (file.version() <= last) {
                Files.writeString(dir.resolve(file.fileName()), file.text(), StandardCharsets.UTF_8);
            }
        }
        TestSchemaServices.migrator(database.dataSource(),
                new SchemaProperties(dir.toUri().toString(), true, database.schemaName()), Clock.systemUTC()).migrate(decision);
    }

    /** A 12.x project with two versions and a criterion of the second linked to the first. */
    private void criterionLinkedToAnotherVersion() throws IOException {
        migrateUpTo(31);
        database.update("INSERT INTO project (id, code, title, display_name, next_issue_no, version, created_by) "
                + "VALUES ('p1', 'P1', 'p1', 'p1', 0, 1, 'user:owner')");
        database.update("INSERT INTO project_version (project_id, id, name) VALUES ('p1', 'v-1', '1.0'), ('p1', 'v-2', '2.0')");
        database.update("INSERT INTO milestone_criterion (id, id_key, project_id, milestone_name, code, criterion_text, state, "
                + "version, created_by) VALUES ('P1-C-1', 'P1-C-1', 'p1', '2.0', 'G-1', 'gate', 'UNKNOWN', 1, 'claude:a')");
        database.update("INSERT INTO project_version_item (project_id, version_id, item_kind, item_id) "
                + "VALUES ('p1', 'v-1', 'criterion', 'P1-C-1')");
    }

    private List<String> history() {
        return database.rows("SELECT author_id, login, entity, entity_id, op, changes, project_id FROM history ORDER BY id")
                .stream().map(Map::values).map(Object::toString).toList();
    }

    private long appliedVersions() {
        return (Long) database.rows("SELECT COUNT(*) AS n FROM schema_history WHERE outcome = 'SUCCEEDED'").getFirst().get("n");
    }

    @Test
    @DisplayName("the migrate of 15.x does not take --criterion-version-links (UNKNOWN_OPTION, exit 2), whatever the value, before anything is changed: the database gets no table")
    void migrateOfThisReleaseDoesNotTakeTheOption(Cli cli) {
        for (String value : List.of("=discard", "=keep", "")) {
            Outcome result = run(cli, new RecordingOutput(), "migrate", OPTION + value);

            assertThat(result.exitCode()).as(value).isEqualTo(ExitStatus.USAGE.code());
            assertThat(result.code()).as(value).contains(ErrorCode.UNKNOWN_OPTION);
        }
        assertThat(database.rows("SELECT COUNT(*) AS n FROM information_schema.tables WHERE table_schema = ?",
                database.schemaName()).getFirst().get("n")).isEqualTo(0L);
    }

    @Test
    @DisplayName("setup does not take --criterion-version-links either (UNKNOWN_OPTION, exit 2)")
    void setupDoesNotTakeTheOption(Cli cli) {
        Outcome result = run(cli, new RecordingOutput(), "setup", OPTION + "=discard");

        assertThat(result.exitCode()).isEqualTo(ExitStatus.USAGE.code());
        assertThat(result.code()).contains(ErrorCode.UNKNOWN_OPTION);
    }

    @Test
    @DisplayName("a 12.x database (V31) with a criterion linked to another version is refused by the upgrade path before V32 (UPGRADE_PATH_REFUSED, exit 1, naming V31 and 17.0.2): the database must step through 14.2.2, 16.1.0 and 17.0.2 first; nothing is changed, no history row is written and no hint is printed")
    void aDatabaseThatNeedsTheDecisionIsRefusedByTheUpgradePath(Cli cli) throws IOException {
        criterionLinkedToAnotherVersion();
        RecordingOutput output = new RecordingOutput();

        Outcome result = run(cli, output, "migrate");

        assertThat(result.exitCode()).isEqualTo(ExitStatus.FAILURE.code());
        assertThat(result.code()).contains(ErrorCode.UPGRADE_PATH_REFUSED);
        assertThat(result.refusal().orElseThrow().arguments()).containsExactly("31", "17.0.2", "56");
        assertThat(output.warnings()).isEmpty();
        assertThat(appliedVersions()).isEqualTo(31);
        assertThat(history()).isEmpty();
        assertThat(database.rows("SELECT COUNT(*) AS n FROM project_version_item").getFirst().get("n")).isEqualTo(1L);
    }

    /**
     * The path of an operator with a 12.x ledger: the {@code migrate} of 14.2.2 with a decision on the links (the real writer of
     * its history rows), the mark that release leaves, the migrations of 16.1.0 and 17.0.2 up to V56, then the {@code migrate} of this release,
     * which passes the upgrade path.
     */
    private Outcome upgradeThrough1422(Cli cli, Decision decision) throws IOException {
        criterionLinkedToAnotherVersion();
        migrateUpTo(35, decision);
        TestSchemaServices.markAs1422(database.dataSource(), Instant.parse("2026-12-07T09:00:00Z"));
        migrateUpTo(56, Decision.NONE);
        return run(cli, new RecordingOutput(), "migrate");
    }

    @Test
    @DisplayName("a link that the migrate of 14.2.2 kept (the LINK row its writer leaves) survives the upgrade to this release and is restored from the history: one archive row with the version id and name of 12.x, the milestone that version became, the source HISTORY_KEEP and the id of that history row, and one CRIT_LINK_RESTORED audit row")
    void aLinkKeptBy1422IsRestoredFromTheHistory(Cli cli) throws IOException {
        assertThat(upgradeThrough1422(cli, Decision.KEEP).exitCode()).isZero();
        Object kept = database.rows("SELECT id FROM history WHERE entity = 'CRITERION' AND op = 'LINK'").getFirst().get("id");
        RecordingOutput output = new RecordingOutput();

        Outcome result = run(cli.withStandardInput(OWNER_LINE), output,
                "criterion-version-links", "restore", "--owner-account=ledger_owner", "--stdin");

        assertThat(result.failure()).isNull();
        assertThat(output.info()).contains(
                "restored: project p1, criterion P1-C-1, version \"1.0\" (v-1) -> milestone \"1.0\" (v-1",
                "source history (kept at the upgrade)", "Restored 1 link(s)");
        assertThat(database.rows("SELECT project_id, criterion_id, version_name, version_id, milestone_id, source_kind, "
                + "history_id FROM criterion_version_link"))
                .extracting(row -> row.values().stream().map(String::valueOf).toList())
                .containsExactly(List.of("p1", "P1-C-1", "1.0", "v-1", "v-1", "HISTORY_KEEP", String.valueOf(kept)));
        assertThat(database.rows("SELECT subject FROM owner_audit WHERE operation = 'CRIT_LINK_RESTORED'"))
                .extracting(row -> row.get("subject")).containsExactly("P1-C-1|1.0");
    }

    @Test
    @DisplayName("a link that the migrate of 14.2.2 discarded (the UNLINK row its writer leaves) is no link to restore after the upgrade to this release: the history source lists none and restore writes nothing")
    void aLinkDiscardedBy1422IsNotRestored(Cli cli) throws IOException {
        assertThat(upgradeThrough1422(cli, Decision.DISCARD).exitCode()).isZero();
        assertThat(database.rows("SELECT op FROM history WHERE entity = 'CRITERION'")).extracting(row -> row.get("op"))
                .containsExactly("UNLINK");
        RecordingOutput output = new RecordingOutput();

        Outcome result = run(cli.withStandardInput(OWNER_LINE), output,
                "criterion-version-links", "restore", "--owner-account=ledger_owner", "--stdin");

        assertThat(result.failure()).isNull();
        assertThat(output.info()).contains("Links: 0", "Restored 0 link(s)");
        assertThat(database.rows("SELECT COUNT(*) AS n FROM criterion_version_link").getFirst().get("n")).isEqualTo(0L);
    }
}
