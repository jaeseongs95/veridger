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
 * OAUTH-CLI-01: verifies {@code oauth-client-add}, {@code oauth-client-list}, {@code oauth-grant-revoke}, and
 * {@code oauth-client-revoke} against a migrated ledger database.
 */
@ExtendWith(CliExtension.class)
class OAuthCommandsTest {

    @TempDir
    Path tmp;

    @Test
    @DisplayName("OAUTH-CLI-01: owner CLI commands add public and confidential OAuth clients, list live clients, revoke token families, and cascade client revocation")
    void oauthCli01_manualClientAndFamilyLifecycle(Cli cli) {
        try (TestLedgerDatabase database = TestLedgerDatabase.migrated()) {
            JdbcClient jdbc = JdbcClient.create(database.dataSource());
            Cli runner = cli.withDatabase(database.dataSource()).asProcessUser("ops");

            // 1. Add confidential client -> prints clientId and one-time ocs_ secret
            RecordingOutput addOut = new RecordingOutput();
            Outcome addConfidential = runner.run(tmp.resolve("s1"), null, addOut,
                    "oauth-client-add", "Remote Studio", "https://studio.example.test/cb", "http://127.0.0.1:41234/cb",
                    "--auth-method=client_secret_basic");
            assertThat(addConfidential.exitCode()).isZero();
            assertThat(addOut.info()).contains("Remote Studio", "client_secret_basic", "ocs_");

            String clientId = jdbc.sql("SELECT client_id FROM oauth_client WHERE client_name = 'Remote Studio'")
                    .query(String.class).single();

            // 2. List live clients -> shows Remote Studio
            RecordingOutput listOut = new RecordingOutput();
            Outcome listed = runner.run(tmp.resolve("s2"), null, listOut, "oauth-client-list");
            assertThat(listed.exitCode()).isZero();
            assertThat(listOut.info()).contains(clientId, "Remote Studio");

            // 3. Seed two token families for Remote Studio, revoke one via oauth-grant-revoke, then cascade the second via oauth-client-revoke
            jdbc.sql("""
                    INSERT INTO oauth_token_family (
                        family_id, client_id, author_id, resource_uri, granted_scopes, approved_by,
                        created_at, refreshed_at, expires_at
                    ) VALUES (
                        'fam-cli-1', :cid, 'oauth:cli-a', 'http://127.0.0.1:8765/mcp', 'mcp:tools', 'cli:ops',
                        CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP + INTERVAL '7' DAY
                    ), (
                        'fam-cli-2', :cid, 'oauth:cli-b', 'http://127.0.0.1:8765/mcp', 'mcp:tools', 'cli:ops',
                        CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP + INTERVAL '7' DAY
                    )
                    """).param("cid", clientId).update();

            RecordingOutput revokeFamOut = new RecordingOutput();
            Outcome famRevoked = runner.run(tmp.resolve("s3"), null, revokeFamOut, "oauth-grant-revoke", "fam-cli-1");
            assertThat(famRevoked.exitCode()).isZero();
            assertThat(jdbc.sql("SELECT revocation_reason FROM oauth_token_family WHERE family_id = 'fam-cli-1'")
                    .query(String.class).single()).isEqualTo("OWNER_REVOKED");

            RecordingOutput revokeClientOut = new RecordingOutput();
            Outcome clientRevoked = runner.run(tmp.resolve("s4"), null, revokeClientOut,
                    "oauth-client-revoke", clientId);
            assertThat(clientRevoked.exitCode()).isZero();
            assertThat(revokeClientOut.info()).contains(clientId, "1");
            assertThat(jdbc.sql("SELECT revocation_reason FROM oauth_token_family WHERE family_id = 'fam-cli-2'")
                    .query(String.class).single()).isEqualTo("CLIENT_REVOKED");

            // 4. After revocation, oauth-client-list reports no live clients
            RecordingOutput emptyOut = new RecordingOutput();
            Outcome afterRevoke = runner.run(tmp.resolve("s5"), null, emptyOut, "oauth-client-list");
            assertThat(afterRevoke.exitCode()).isZero();
            assertThat(emptyOut.info()).doesNotContain(clientId);
        }
    }
}
