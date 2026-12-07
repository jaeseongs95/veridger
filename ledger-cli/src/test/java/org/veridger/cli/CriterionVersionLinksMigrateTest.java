// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.veridger.cli.support.CliExtension;
import org.veridger.cli.support.CliExtension.Cli;
import org.veridger.cli.support.CliExtension.Outcome;
import org.veridger.cli.support.EnglishMessages;
import org.veridger.cli.support.RecordingOutput;
import org.veridger.cli.support.TestLedgerDatabase;
import org.veridger.database.schema.MigrationFile;
import org.veridger.database.schema.SchemaProperties;
import org.veridger.testing.database.TestSchemaServices;

/**
 * {@code migrate --criterion-version-links=discard|keep} on a 12.x database (schema V31) with a release criterion linked to a
 * version other than its own milestone: the option is checked before anything is changed, the run without it stops and names the
 * option, and each value records what it decided in the history of the criterion. The database is a schema of its own in the
 * PostgreSQL of the test PC, brought to V31 with the shipped files.
 */
@ExtendWith({ CliExtension.class, EnglishMessages.class })
class CriterionVersionLinksMigrateTest {

    private static final String OPTION = "--criterion-version-links";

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
        return cli.withDatabase(database.dataSource()).asProcessUser("alice").run(tmp.resolve("secrets"), null, output, args);
    }

    /** The shipped schema files up to {@code last}, applied by the migrator of the tests. */
    private void migrateUpTo(int last) throws IOException {
        Path dir = Files.createDirectories(tmp.resolve("v" + last));
        for (MigrationFile file : MigrationFile.load(new PathMatchingResourcePatternResolver(), SchemaProperties.DEFAULT_LOCATION)) {
            if (file.version() <= last) {
                Files.writeString(dir.resolve(file.fileName()), file.text(), StandardCharsets.UTF_8);
            }
        }
        TestSchemaServices.migrator(database.dataSource(),
                new SchemaProperties(dir.toUri().toString(), true, database.schemaName()), Clock.systemUTC()).migrate();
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

    @ParameterizedTest
    @ValueSource(strings = { "=archive", "=Discard", "=discard,keep" })
    @DisplayName("I0221-07: a value of --criterion-version-links other than discard or keep is INVALID_OPTION_VALUE (exit 2), and no value at all MISSING_OPTION_VALUE, before anything is changed: the database gets no table")
    void anotherValueIsRefusedBeforeAnythingChanges(String value, Cli cli) {
        Outcome result = run(cli, new RecordingOutput(), "migrate", OPTION + value);

        assertThat(result.exitCode()).isEqualTo(ExitStatus.USAGE.code());
        assertThat(result.code()).contains(ErrorCode.INVALID_OPTION_VALUE);
        assertThat(run(cli, new RecordingOutput(), "migrate", OPTION).code()).contains(ErrorCode.MISSING_OPTION_VALUE);
        assertThat(database.rows("SELECT COUNT(*) AS n FROM information_schema.tables WHERE table_schema = ?",
                database.schemaName()).getFirst().get("n")).isEqualTo(0L);
    }

    @Test
    @DisplayName("I0221-07: setup does not take --criterion-version-links (UNKNOWN_OPTION, exit 2): the decision belongs to an upgrade")
    void setupDoesNotTakeTheOption(Cli cli) {
        Outcome result = run(cli, new RecordingOutput(), "setup", OPTION + "=discard");

        assertThat(result.exitCode()).isEqualTo(ExitStatus.USAGE.code());
        assertThat(result.code()).contains(ErrorCode.UNKNOWN_OPTION);
    }

    @Test
    @DisplayName("I0221-08: migrate without the option stops before V32 (MIGRATION_FAILED, exit 1) and names --criterion-version-links=discard and keep on standard error; nothing is changed")
    void withoutTheOptionTheRunStopsAndNamesIt(Cli cli) throws IOException {
        criterionLinkedToAnotherVersion();
        RecordingOutput output = new RecordingOutput();

        Outcome result = run(cli, output, "migrate");

        assertThat(result.exitCode()).isEqualTo(ExitStatus.FAILURE.code());
        assertThat(result.code()).contains(ErrorCode.MIGRATION_FAILED);
        assertThat(output.warnings()).singleElement().asString().contains("V32").contains(OPTION + "=discard")
                .contains(OPTION + "=keep");
        assertThat(appliedVersions()).isEqualTo(31);
        assertThat(history()).isEmpty();
    }

    @Test
    @DisplayName("I0221-08: migrate --criterion-version-links=discard upgrades the database and records the removed link in one UNLINK history row of the criterion, written as the owner through the admin channel")
    void discardUpgradesAndRecordsTheRemoval(Cli cli) throws IOException {
        criterionLinkedToAnotherVersion();
        RecordingOutput output = new RecordingOutput();

        Outcome result = run(cli, output, "migrate", OPTION + "=discard");

        assertThat(result.exitCode()).isZero();
        assertThat(output.warnings()).isEmpty();
        assertThat(history()).containsExactly("[user:owner, ledger_admin, CRITERION, P1-C-1, UNLINK, "
                + "{\"project_version\":[\"1.0\",null],\"project_version_id\":[\"v-1\",null],"
                + "\"criterion_version_link\":[null,\"discard\"]}, p1]");
        assertThat(database.rows("SELECT milestone_id FROM milestone_criterion").getFirst().get("milestone_id")).isEqualTo("v-2");
    }

    @Test
    @DisplayName("I0221-08: migrate --criterion-version-links=keep upgrades the database and records the link in one LINK history row of the criterion with criterion_version_link=keep")
    void keepUpgradesAndRecordsTheLink(Cli cli) throws IOException {
        criterionLinkedToAnotherVersion();

        Outcome result = run(cli, new RecordingOutput(), "migrate", OPTION + "=keep");

        assertThat(result.exitCode()).isZero();
        assertThat(history()).containsExactly("[user:owner, ledger_admin, CRITERION, P1-C-1, LINK, "
                + "{\"project_version\":[null,\"1.0\"],\"project_version_id\":[null,\"v-1\"],"
                + "\"criterion_version_link\":[null,\"keep\"]}, p1]");
    }

    @Test
    @DisplayName("I0221-08: a run with the option that another check of V32 stops does not repeat the hint (the option was given); a stop of another schema version names no option")
    void noHintWhenTheOptionWasGivenOrAnotherVersionStops(Cli cli) throws IOException {
        criterionLinkedToAnotherVersion();
        database.update("INSERT INTO project_version_item (project_id, version_id, item_kind, item_id) "
                + "VALUES ('p1', 'v-missing', 'issue', 'P1-I-0001')");
        RecordingOutput given = new RecordingOutput();

        Outcome withOption = run(cli, given, "migrate", OPTION + "=discard");

        assertThat(withOption.code()).contains(ErrorCode.MIGRATION_FAILED);
        assertThat(given.warnings()).isEmpty();
        assertThat(history()).isEmpty();

        database.update("DELETE FROM project_version_item");
        migrateUpTo(32);
        database.update("INSERT INTO project (id, code, title, display_name, next_issue_no, version, created_by) "
                + "VALUES ('p2', 'P2', 'p2', 'p2', 0, 1, 'user:owner')");
        database.update("INSERT INTO milestone (id, project_id, name, status) VALUES ('m-other', 'p2', '9.0', 'ACTIVE')");
        database.update("INSERT INTO milestone_item (project_id, milestone_id, item_kind, item_id) "
                + "VALUES ('p1', 'm-other', 'issue', 'P1-I-0001')");
        RecordingOutput v33 = new RecordingOutput();

        Outcome stopped = run(cli, v33, "migrate");

        assertThat(stopped.code()).contains(ErrorCode.MIGRATION_FAILED);
        assertThat(v33.warnings()).isEmpty();
    }
}
