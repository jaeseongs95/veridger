// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.commandline.testing.OpenCli;
import org.veridger.commandline.testing.Outcome;
import org.veridger.commandline.testing.RecordingOutput;
import org.veridger.servertool.support.CliExtension;
import org.veridger.servertool.support.CliExtension.Cli;
import org.veridger.servertool.support.TestLedgerDatabase;
import org.veridger.testplatform.database.TestSql;

/**
 * OAP-09 (CLI): {@code oauth-key-retire <key-id>} retires a {@code VERIFY_ONLY} signing key and prints when, answers
 * a key retired before without a change, and refuses the active key and an unknown key as {@code LEDGER_REFUSED}.
 * OAP-20 (CLI): the retirement is recorded once in the owner audit trail with the process user as its actor; the
 * second call and the refusals record nothing.
 */
@VeridgerKind("INT")
@ExtendWith(CliExtension.class)
class OAuthKeyRetireCommandTest {

    private static final String ACTIVE = "a0000000000000000000000000000001";
    private static final String OLD = "b0000000000000000000000000000002";

    @TempDir
    Path tmp;

    private static List<Map<String, @Nullable Object>> audit(JdbcClient jdbc) {
        return jdbc.sql("SELECT actor, operation, subject FROM owner_audit").query().listOfRows();
    }

    private static String state(JdbcClient jdbc, String keyId) {
        return jdbc.sql("SELECT key_state FROM oauth_signing_key WHERE key_id = :kid").param("kid", keyId)
                .query(String.class).single();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9031")
    @Test
    @DisplayName("OAP-09: oauth-key-retire retires a key that no longer signs, answers a second call without a change, and refuses the active key and an unknown key")
    void retiresAVerifyOnlyKey(Cli cli) {
        try (TestLedgerDatabase database = TestLedgerDatabase.migrated();
                OpenCli program = cli.withDatabase(database.dataSource()).asProcessUser("ops")
                        .open(tmp.resolve("secrets"), null, new RecordingOutput(), "oauth-client-list")) {
            JdbcClient jdbc = TestSql.client(database.dataSource());
            jdbc.sql("""
                    INSERT INTO oauth_signing_key (key_id, public_key, key_state, created_at, retired_at) VALUES
                    (:active, 'MCowBQYDK2VwAyEAactive', 'ACTIVE', CURRENT_TIMESTAMP - INTERVAL '2' DAY, NULL),
                    (:old, 'MCowBQYDK2VwAyEAold', 'VERIFY_ONLY', CURRENT_TIMESTAMP - INTERVAL '9' DAY, NULL)
                    """).param("active", ACTIVE).param("old", OLD).update();

            RecordingOutput retiredOut = new RecordingOutput();
            Outcome retired = program.run(retiredOut, "oauth-key-retire", OLD);
            assertThat(retired.exitCode()).isZero();
            // the messages are checked by what both languages carry: the key id, the setting and the time
            assertThat(retiredOut.info()).contains(OLD, "ledger.mcp.oauth.access-token-ttl", "24h");
            assertThat(state(jdbc, OLD)).isEqualTo("RETIRED");
            assertThat(audit(jdbc)).containsExactly(
                    Map.of("actor", "cli:ops", "operation", "OAUTH_KEY_RETIRED", "subject", OLD));
            String retiredAt = jdbc.sql("SELECT retired_at FROM oauth_signing_key WHERE key_id = :kid")
                    .param("kid", OLD).query(java.sql.Timestamp.class).single().toInstant().toString();

            RecordingOutput againOut = new RecordingOutput();
            Outcome again = program.run(againOut, "oauth-key-retire", " " + OLD + " ");
            assertThat(again.exitCode()).isZero();
            assertThat(againOut.info()).contains(OLD, retiredAt).doesNotContain("access-token-ttl");

            Outcome activeRefused = program.run(new RecordingOutput(), "oauth-key-retire",
                    ACTIVE);
            assertThat(activeRefused.exitCode()).isNotZero();
            assertThat(activeRefused.code()).contains(ServerErrorCode.LEDGER_REFUSED);
            assertThat(activeRefused.refusal().orElseThrow().arguments().getFirst()).contains("OAUTH_KEY_ACTIVE");
            assertThat(state(jdbc, ACTIVE)).isEqualTo("ACTIVE");

            Outcome unknown = program.run(new RecordingOutput(), "oauth-key-retire",
                    "c0000000000000000000000000000003");
            assertThat(unknown.exitCode()).isNotZero();
            assertThat(unknown.code()).contains(ServerErrorCode.LEDGER_REFUSED);
            assertThat(unknown.refusal().orElseThrow().arguments().getFirst()).startsWith("NOT_FOUND");
            assertThat(audit(jdbc)).as("the second call and the refusals are not audited").hasSize(1);
        }
    }
}
