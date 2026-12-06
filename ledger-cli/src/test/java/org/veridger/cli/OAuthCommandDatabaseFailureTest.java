// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.veridger.cli.support.CliExtension;
import org.veridger.cli.support.CliExtension.Cli;
import org.veridger.cli.support.CliExtension.Outcome;
import org.veridger.cli.support.RecordingOutput;
import org.veridger.cli.support.TestLedgerDatabase;

/**
 * OCV-11: an OAuth owner command whose statement the database refuses (here the table of the OAuth clients is gone
 * from under an up-to-date schema history) ends as DATABASE_FAILED, exit 1, with nothing printed as a result and
 * nothing written, not as an unhandled exception or as a refusal of the ledger.
 */
@ExtendWith(CliExtension.class)
class OAuthCommandDatabaseFailureTest {

    @TempDir
    Path tmp;

    @Test
    @DisplayName("OCV-11: oauth-client-list and oauth-client-add on a ledger whose oauth_client table the database no longer has fail with DATABASE_FAILED (exit 1), print no client and write no owner audit row")
    void aDatabaseFailureOfAnOAuthCommandIsDatabaseFailed(Cli cli) {
        try (TestLedgerDatabase database = TestLedgerDatabase.migrated()) {
            JdbcClient jdbc = JdbcClient.create(database.dataSource());
            Cli runner = cli.withDatabase(database.dataSource()).asProcessUser("ops");
            long audits = jdbc.sql("SELECT COUNT(*) FROM owner_audit").query(Long.class).single();
            jdbc.sql("ALTER TABLE oauth_client RENAME TO oauth_client_moved").update();

            RecordingOutput listed = new RecordingOutput();
            Outcome list = runner.run(tmp.resolve("l"), null, listed, "oauth-client-list");
            RecordingOutput added = new RecordingOutput();
            Outcome add = runner.run(tmp.resolve("a"), null, added, "oauth-client-add", "Gone",
                    "https://client.example.test/cb");

            for (Outcome failed : new Outcome[] {list, add}) {
                assertThat(failed.exitCode()).isEqualTo(ExitStatus.FAILURE.code());
                assertThat(failed.code()).contains(ErrorCode.DATABASE_FAILED);
            }
            assertThat(listed.info()).isEmpty();
            assertThat(added.info()).doesNotContain("Gone");
            jdbc.sql("ALTER TABLE oauth_client_moved RENAME TO oauth_client").update();
            assertThat(jdbc.sql("SELECT COUNT(*) FROM owner_audit").query(Long.class).single())
                    .as("the add was rolled back with its audit row").isEqualTo(audits);
            assertThat(jdbc.sql("SELECT COUNT(*) FROM oauth_client").query(Long.class).single()).isZero();
        }
    }
}
