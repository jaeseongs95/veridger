// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.commandline.ExitStatus;
import org.veridger.commandline.testing.OpenCli;
import org.veridger.commandline.testing.Outcome;
import org.veridger.commandline.testing.RecordingOutput;
import org.veridger.servertool.support.CliExtension;
import org.veridger.servertool.support.CliExtension.Cli;
import org.veridger.servertool.support.TestLedgerDatabase;
import org.veridger.testplatform.database.TestSql;

/**
 * OCV-11: an OAuth owner command whose statement the database refuses (here the table of the OAuth clients is gone
 * from under an up-to-date schema history) ends as DATABASE_FAILED, exit 1, with nothing printed as a result and
 * nothing written, not as an unhandled exception or as a refusal of the ledger.
 */
@VeridgerKind("INT")
@ExtendWith(CliExtension.class)
class OAuthCommandDatabaseFailureTest {

    @TempDir
    Path tmp;

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9025")
    @Test
    @DisplayName("OCV-11: oauth-client-list and oauth-client-add on a ledger whose oauth_client table the database no longer has fail with DATABASE_FAILED (exit 1), print no client and write no owner audit row")
    void aDatabaseFailureOfAnOAuthCommandIsDatabaseFailed(Cli cli) {
        try (TestLedgerDatabase database = TestLedgerDatabase.migrated();
                OpenCli program = cli.withDatabase(database.dataSource()).asProcessUser("ops")
                        .open(tmp.resolve("secrets"), null, new RecordingOutput(), "oauth-client-list")) {
            JdbcClient jdbc = TestSql.client(database.dataSource());
            long audits = jdbc.sql("SELECT COUNT(*) FROM owner_audit").query(Long.class).single();
            jdbc.sql("DROP TABLE oauth_client CASCADE").update();

            RecordingOutput listed = new RecordingOutput();
            Outcome list = program.run(listed, "oauth-client-list");
            RecordingOutput added = new RecordingOutput();
            Outcome add = program.run(added, "oauth-client-add", "Gone",
                    "https://client.example.test/cb");

            for (Outcome failed : new Outcome[] {list, add}) {
                assertThat(failed.exitCode()).isEqualTo(ExitStatus.FAILURE.code());
                assertThat(failed.code()).contains(ServerErrorCode.DATABASE_FAILED);
            }
            assertThat(listed.info()).isEmpty();
            assertThat(added.info()).doesNotContain("Gone");
            assertThat(jdbc.sql("SELECT COUNT(*) FROM owner_audit").query(Long.class).single())
                    .as("the add was rolled back with its audit row").isEqualTo(audits);
        }
    }
}
