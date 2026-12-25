// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.commandline.testing.OpenCli;
import org.veridger.commandline.testing.RecordingOutput;
import org.veridger.servertool.support.CliExtension;
import org.veridger.servertool.support.CliExtension.Cli;
import org.veridger.servertool.support.TestLedgerDatabase;
import org.veridger.testplatform.database.TestSql;

/**
 * OCV-10: the owner commands of {@code ledger-cli} that are not OAuth commands write nothing of OAuth. A freshly
 * migrated ledger on which the owner adds a project, grants and revokes a session and lists the OAuth clients and token
 * families keeps every OAuth table empty, the OAuth counters at 0 and no OAuth owner audit row; only an OAuth command
 * that changes something ({@link OAuthCommandsTest}) writes there.
 */
@VeridgerKind("INT")
@ExtendWith(CliExtension.class)
class OAuthOffWritesNothingTest {

    private static final List<String> OAUTH_TABLES = List.of("oauth_auth_code", "oauth_client", "oauth_refresh_token",
            "oauth_signing_key", "oauth_token_family");

    @TempDir
    Path tmp;

    private static Map<String, Long> oauthState(JdbcClient jdbc) {
        Map<String, Long> state = new TreeMap<>();
        for (String table : OAUTH_TABLES) {
            state.put(table, jdbc.sql("SELECT COUNT(*) FROM " + table).query(Long.class).single());
        }
        for (String counter : List.of("OAUTH_SIGNING_KEY", "OAUTH_AUTH_CODE")) {
            state.put(counter, jdbc.sql("SELECT issued_no FROM id_counter WHERE name = :name").param("name", counter)
                    .query(Long.class).single());
        }
        state.put("owner_audit OAUTH_*", jdbc.sql("SELECT COUNT(*) FROM owner_audit WHERE operation LIKE 'OAUTH%'")
                .query(Long.class).single());
        return state;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9032")
    @Test
    @DisplayName("OCV-10: project-add, grant, revoke, grants, oauth-client-list and oauth-grant-list on a fresh ledger succeed and leave every OAuth table empty, the OAuth counters at 0 and no OAuth owner audit row")
    void ownerCommandsWriteNothingOfOAuth(Cli cli) {
        try (TestLedgerDatabase database = TestLedgerDatabase.migrated()) {
            JdbcClient jdbc = TestSql.client(database.dataSource());
            Map<String, Long> untouched = new TreeMap<>();
            OAUTH_TABLES.forEach(table -> untouched.put(table, 0L));
            untouched.put("OAUTH_SIGNING_KEY", 0L);
            untouched.put("OAUTH_AUTH_CODE", 0L);
            untouched.put("owner_audit OAUTH_*", 0L);
            assertThat(oauthState(jdbc)).as("after the migration").isEqualTo(untouched);

            List<String[]> commands = List.of(
                    new String[] {"project-add", "off", "OFF", "OAuth off"},
                    new String[] {"grant", "claude:off-author", "off", "issue_create"},
                    new String[] {"grants"},
                    new String[] {"revoke", "claude:off-author", "off"},
                    new String[] {"oauth-client-list"},
                    new String[] {"oauth-grant-list"});
            try (OpenCli program = cli.withDatabase(database.dataSource()).asProcessUser("ops")
                    .open(tmp.resolve("secrets"), null, new RecordingOutput(), "codes")) {
                for (String[] command : commands) {
                    assertThat(program.run(new RecordingOutput(), command).exitCode())
                            .as(String.join(" ", command)).isZero();
                }
            }
            assertThat(jdbc.sql("SELECT COUNT(*) FROM owner_audit").query(Long.class).single())
                    .as("the commands did write their own audit rows").isGreaterThanOrEqualTo(3);
            assertThat(oauthState(jdbc)).as("after the commands").isEqualTo(untouched);
        }
    }
}
