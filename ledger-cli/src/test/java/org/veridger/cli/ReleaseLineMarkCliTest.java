// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.veridger.cli.support.CliExtension;
import org.veridger.cli.support.CliExtension.Cli;
import org.veridger.cli.support.CliExtension.Outcome;
import org.veridger.cli.support.EnglishMessages;
import org.veridger.cli.support.RecordingOutput;
import org.veridger.cli.support.TestLedgerDatabase;

/**
 * The mark of the release line through the commands: {@code setup} of a new installation and {@code migrate} leave the row of the
 * mark in {@code schema_history}, a second {@code migrate} adds none, and the application account that the grants were applied to
 * can read the mark but can neither remove it nor write one.
 */
@ExtendWith({ CliExtension.class, EnglishMessages.class })
class ReleaseLineMarkCliTest {

    private static final String MARKS = "SELECT version, attempt, outcome FROM schema_history WHERE script = 'release-line:14.2.2'";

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

    private Outcome run(Cli cli, String... args) {
        return cli.withDatabase(database.dataSource()).withApplicationAccount(database.applicationDataSource(true))
                .asProcessUser("alice").run(tmp.resolve("secrets"), null, new RecordingOutput(), args);
    }

    private List<String> marks() {
        return database.rows(MARKS).stream().map(Map::values).map(Object::toString).toList();
    }

    @Test
    @DisplayName("RLM-09: setup of a new installation leaves the mark: one SUCCEEDED row of V35 after its attempt")
    void setupMarksTheReleaseLine(Cli cli) {
        assertThat(run(cli, "setup", "--app-account=" + database.appAccount()).exitCode()).isZero();

        assertThat(marks()).containsExactly("[35, 2, SUCCEEDED]");
    }

    @Test
    @DisplayName("RLM-10: migrate leaves the mark and a second migrate adds none; the application account reads it and may neither delete nor insert a row of the history")
    void migrateMarksOnceAndTheApplicationAccountCannotChangeIt(Cli cli) {
        assertThat(run(cli, "migrate", "--app-account=" + database.appAccount()).exitCode()).isZero();
        assertThat(run(cli, "migrate").exitCode()).isZero();

        assertThat(marks()).containsExactly("[35, 2, SUCCEEDED]");
        JdbcTemplate app = database.asAppAccount();
        assertThat(app.queryForObject("SELECT COUNT(*) FROM schema_history WHERE script = 'release-line:14.2.2'", Long.class))
                .isOne();
        assertThat(catchThrowable(() -> app.update("DELETE FROM schema_history WHERE script = 'release-line:14.2.2'")))
                .isInstanceOf(DataAccessException.class);
        assertThat(catchThrowable(() -> app.update("INSERT INTO schema_history (version, attempt, script, digest, applied_at, "
                + "outcome) VALUES (35, 9, 'release-line:14.2.2', '" + "0".repeat(64) + "', LOCALTIMESTAMP, 'SUCCEEDED')")))
                .isInstanceOf(DataAccessException.class);
        assertThat(marks()).containsExactly("[35, 2, SUCCEEDED]");
    }
}
