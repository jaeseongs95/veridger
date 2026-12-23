// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.cli.support.CliExtension;
import org.veridger.cli.support.CliExtension.Cli;
import org.veridger.cli.support.CliExtension.Outcome;
import org.veridger.cli.support.RecordingOutput;
import org.veridger.cli.support.TestLedgerDatabase;

/**
 * OAUTH-CLI-01: verifies {@code oauth-client-add}, {@code oauth-client-list}, {@code oauth-grant-revoke}, and
 * {@code oauth-client-revoke} against a migrated ledger database.
 */
@VeridgerKind("INT")
@ExtendWith(CliExtension.class)
class OAuthCommandsTest {

    @TempDir
    Path tmp;

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9026")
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

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9027")
    @Test
    @DisplayName("OAW-13: oauth-grant-list prints one line per live token family with its family ID, author, client and "
            + "scopes, filtered by --client; revoked families are not listed and an empty list is said once")
    void oaw13_grantListShowsFamilyIds(Cli cli) {
        try (TestLedgerDatabase database = TestLedgerDatabase.migrated()) {
            JdbcClient jdbc = JdbcClient.create(database.dataSource());
            Cli runner = cli.withDatabase(database.dataSource()).asProcessUser("ops");

            RecordingOutput empty = new RecordingOutput();
            assertThat(runner.run(tmp.resolve("g0"), null, empty, "oauth-grant-list").exitCode()).isZero();
            assertThat(empty.info()).isNotBlank().doesNotContain("fam-");

            String first = addClient(runner, jdbc, "g1", "List One");
            String second = addClient(runner, jdbc, "g2", "List Two");
            family(jdbc, "fam-list-1", first, "oauth:list-a", "mcp:tools offline_access");
            family(jdbc, "fam-list-2", second, "oauth:list-b", "mcp:tools");
            family(jdbc, "fam-list-3", second, "oauth:list-c", "mcp:tools");
            assertThat(runner.run(tmp.resolve("g3"), null, new RecordingOutput(), "oauth-grant-revoke", "fam-list-3")
                    .exitCode()).isZero();

            RecordingOutput all = new RecordingOutput();
            assertThat(runner.run(tmp.resolve("g4"), null, all, "oauth-grant-list").exitCode()).isZero();
            assertThat(lineOf(all, "fam-list-1")).startsWith("fam-list-1 ").contains(" oauth:list-a ", " " + first + " ",
                    " mcp:tools offline_access ");
            assertThat(lineOf(all, "fam-list-2")).startsWith("fam-list-2 ").contains(" oauth:list-b ", " " + second + " ");
            assertThat(all.info()).doesNotContain("fam-list-3");

            RecordingOutput one = new RecordingOutput();
            assertThat(runner.run(tmp.resolve("g5"), null, one, "oauth-grant-list", "--client=" + second).exitCode())
                    .isZero();
            assertThat(one.info()).contains("fam-list-2").doesNotContain("fam-list-1");

            RecordingOutput none = new RecordingOutput();
            assertThat(runner.run(tmp.resolve("g6"), null, none, "oauth-grant-list", "--client=oc_nobody").exitCode())
                    .isZero();
            assertThat(none.info()).isNotBlank().doesNotContain("fam-");
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9028")
    @Test
    @DisplayName("OAW-14: a second oauth-grant-revoke and a second oauth-client-revoke fail (exit 1, NO_LIVE_OAUTH_GRANT, "
            + "NO_LIVE_OAUTH_CLIENT) without a second audit row; an unknown ID fails the same way and audits nothing")
    void oaw14_secondRevokeIsRefused(Cli cli) {
        try (TestLedgerDatabase database = TestLedgerDatabase.migrated()) {
            JdbcClient jdbc = JdbcClient.create(database.dataSource());
            Cli runner = cli.withDatabase(database.dataSource()).asProcessUser("ops");
            String clientId = addClient(runner, jdbc, "r1", "Twice");
            family(jdbc, "fam-twice", clientId, "oauth:twice", "mcp:tools");

            assertThat(runner.run(tmp.resolve("r2"), null, new RecordingOutput(), "oauth-grant-revoke", "fam-twice")
                    .exitCode()).isZero();
            Outcome again = runner.run(tmp.resolve("r3"), null, new RecordingOutput(), "oauth-grant-revoke", "fam-twice");
            assertThat(again.exitCode()).isEqualTo(ExitStatus.FAILURE.code());
            assertThat(again.code()).contains(ErrorCode.NO_LIVE_OAUTH_GRANT);
            assertThat(audits(jdbc, "OAUTH_GRANT_REVOKED")).isEqualTo(1);

            assertThat(runner.run(tmp.resolve("r4"), null, new RecordingOutput(), "oauth-client-revoke", clientId)
                    .exitCode()).isZero();
            Outcome clientAgain = runner.run(tmp.resolve("r5"), null, new RecordingOutput(), "oauth-client-revoke",
                    clientId);
            assertThat(clientAgain.exitCode()).isEqualTo(ExitStatus.FAILURE.code());
            assertThat(clientAgain.code()).contains(ErrorCode.NO_LIVE_OAUTH_CLIENT);
            assertThat(audits(jdbc, "OAUTH_CLIENT_REVOKED")).isEqualTo(1);

            Outcome unknownClient = runner.run(tmp.resolve("r6"), null, new RecordingOutput(), "oauth-client-revoke",
                    "oc_missing");
            Outcome unknownFamily = runner.run(tmp.resolve("r7"), null, new RecordingOutput(), "oauth-grant-revoke",
                    "fam-missing");
            assertThat(unknownClient.exitCode()).isEqualTo(ExitStatus.FAILURE.code());
            assertThat(unknownClient.code()).contains(ErrorCode.NO_LIVE_OAUTH_CLIENT);
            assertThat(unknownFamily.exitCode()).isEqualTo(ExitStatus.FAILURE.code());
            assertThat(unknownFamily.code()).contains(ErrorCode.NO_LIVE_OAUTH_GRANT);
            assertThat(audits(jdbc, "OAUTH_GRANT_REVOKED")).isEqualTo(1);
            assertThat(audits(jdbc, "OAUTH_CLIENT_REVOKED")).isEqualTo(1);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9029")
    @Test
    @DisplayName("OAW-15: oauth-client-add without --auth-method registers a public client (auth none, no secret printed, "
            + "no secret hash stored); a redirect URI the policy refuses fails with exit 1 (LEDGER_REFUSED) and registers "
            + "nothing; a missing redirect URI or client ID is a usage error (exit 2)")
    void oaw15_publicClientAndRefusedInput(Cli cli) {
        try (TestLedgerDatabase database = TestLedgerDatabase.migrated()) {
            JdbcClient jdbc = JdbcClient.create(database.dataSource());
            Cli runner = cli.withDatabase(database.dataSource()).asProcessUser("ops");

            RecordingOutput publicOut = new RecordingOutput();
            Outcome added = runner.run(tmp.resolve("p1"), null, publicOut, "oauth-client-add", "Public Tool",
                    "http://127.0.0.1:41000/cb");
            assertThat(added.exitCode()).isZero();
            assertThat(publicOut.info()).contains("Public Tool", "none").doesNotContain("ocs_");
            assertThat(publicOut.info().lines()).hasSize(1);
            assertThat(jdbc.sql("SELECT COUNT(*) FROM oauth_client WHERE client_name = 'Public Tool' "
                    + "AND auth_method = 'NONE' AND secret_hash IS NULL").query(Integer.class).single()).isEqualTo(1);

            for (String refused : new String[] {"http://remote.example.test/cb", "https://cb.example.test/cb#frag",
                    "not a uri"}) {
                Outcome bad = runner.run(tmp.resolve("p2"), null, new RecordingOutput(), "oauth-client-add", "Bad Uri",
                        refused);
                assertThat(bad.exitCode()).as(refused).isEqualTo(ExitStatus.FAILURE.code());
                assertThat(bad.code()).as(refused).contains(ErrorCode.LEDGER_REFUSED);
            }
            assertThat(jdbc.sql("SELECT COUNT(*) FROM oauth_client WHERE client_name = 'Bad Uri'").query(Integer.class)
                    .single()).isZero();

            Outcome noUri = runner.run(tmp.resolve("p3"), null, new RecordingOutput(), "oauth-client-add", "No Uri");
            Outcome noClient = runner.run(tmp.resolve("p4"), null, new RecordingOutput(), "oauth-client-revoke");
            Outcome noFamily = runner.run(tmp.resolve("p5"), null, new RecordingOutput(), "oauth-grant-revoke");
            for (Outcome usage : List.of(noUri, noClient, noFamily)) {
                assertThat(usage.exitCode()).isEqualTo(ExitStatus.USAGE.code());
                assertThat(usage.code()).contains(ErrorCode.MISSING_ARGUMENT);
            }
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9030")
    @Test
    @DisplayName("Local OAuth recovery CLI commands: oauth-setting inspects and narrows to PAUSED/OFF while refusing ON; oauth-grant-revoke --all revokes every active family with audit; oauth-key-rotate queues rotation and enforces cooldown")
    void localOAuthRecoveryCommandsWorkWithoutAdminWeb(Cli cli) {
        try (TestLedgerDatabase database = TestLedgerDatabase.migrated()) {
            JdbcClient jdbc = JdbcClient.create(database.dataSource());
            Cli runner = cli.withDatabase(database.dataSource()).asProcessUser("ops");

            // 1. oauth-setting inspects current state, narrows to PAUSED and OFF, refuses widening to ON
            RecordingOutput shown = new RecordingOutput();
            assertThat(runner.run(tmp.resolve("rec1"), null, shown, "oauth-setting").exitCode()).isZero();
            assertThat(shown.info()).contains("ON");

            RecordingOutput paused = new RecordingOutput();
            assertThat(runner.run(tmp.resolve("rec2"), null, paused, "oauth-setting", "--state=PAUSED").exitCode()).isZero();
            assertThat(paused.info()).contains("PAUSED");
            assertThat(jdbc.sql("SELECT op_state FROM oauth_setting WHERE id = 1")
                    .query(String.class).single()).isEqualTo("PAUSED");

            RecordingOutput off = new RecordingOutput();
            assertThat(runner.run(tmp.resolve("rec3"), null, off, "oauth-setting", "--state=OFF").exitCode()).isZero();
            assertThat(off.info()).contains("OFF");
            assertThat(jdbc.sql("SELECT op_state FROM oauth_setting WHERE id = 1")
                    .query(String.class).single()).isEqualTo("OFF");
            assertThat(audits(jdbc, "OAUTH_SETTING_SET")).isEqualTo(2);

            Outcome widen = runner.run(tmp.resolve("rec4"), null, new RecordingOutput(), "oauth-setting", "--state=ON");
            assertThat(widen.exitCode()).isEqualTo(ExitStatus.FAILURE.code());
            assertThat(widen.code()).contains(ErrorCode.LEDGER_REFUSED);
            assertThat(jdbc.sql("SELECT op_state FROM oauth_setting WHERE id = 1")
                    .query(String.class).single()).isEqualTo("OFF");

            // 2. oauth-grant-revoke --all --reason=... revokes all active families and writes OAUTH_GRANT_REV_ALL audit
            String c1 = addClient(runner, jdbc, "rec5", "Bulk One");
            String c2 = addClient(runner, jdbc, "rec6", "Bulk Two");
            family(jdbc, "fam-bulk-1", c1, "oauth:bulk-a", "mcp:tools");
            family(jdbc, "fam-bulk-2", c2, "oauth:bulk-b", "mcp:tools");

            RecordingOutput revokeAllOut = new RecordingOutput();
            Outcome revokedAll = runner.run(tmp.resolve("rec7"), null, revokeAllOut, "oauth-grant-revoke", "--all",
                    "--reason=Incident response revoke all");
            assertThat(revokedAll.exitCode()).isZero();
            assertThat(revokeAllOut.info()).contains("2");
            assertThat(jdbc.sql("SELECT COUNT(*) FROM oauth_token_family WHERE revoked_at IS NULL")
                    .query(Integer.class).single()).isZero();
            assertThat(audits(jdbc, "OAUTH_GRANT_REV_ALL")).isEqualTo(1);

            // 3. oauth-key-rotate queues one PENDING rotation request and enforces cooldown on immediate repeat
            RecordingOutput rotateOut = new RecordingOutput();
            Outcome rotated = runner.run(tmp.resolve("rec8"), null, rotateOut, "oauth-key-rotate",
                    "--note=Scheduled rotation");
            assertThat(rotated.exitCode()).isZero();
            assertThat(jdbc.sql("SELECT COUNT(*) FROM oauth_key_request WHERE fulfilled_at IS NULL")
                    .query(Integer.class).single()).isEqualTo(1);
            assertThat(audits(jdbc, "OAUTH_KEY_ROTATE")).isEqualTo(1);

            Outcome rotateCooldown = runner.run(tmp.resolve("rec9"), null, new RecordingOutput(), "oauth-key-rotate",
                    "--note=Too soon");
            assertThat(rotateCooldown.exitCode()).isEqualTo(ExitStatus.FAILURE.code());
            assertThat(rotateCooldown.code()).contains(ErrorCode.LEDGER_REFUSED);
            assertThat(jdbc.sql("SELECT COUNT(*) FROM oauth_key_request WHERE fulfilled_at IS NULL")
                    .query(Integer.class).single()).isEqualTo(1);
        }
    }

    private static String lineOf(RecordingOutput output, String familyId) {
        return output.info().lines().filter(line -> line.contains(familyId)).findFirst()
                .orElseThrow(() -> new AssertionError("no line for " + familyId + " in " + output.info()));
    }

    private String addClient(Cli runner, JdbcClient jdbc, String step, String name) {
        assertThat(runner.run(tmp.resolve(step), null, new RecordingOutput(), "oauth-client-add", name,
                "https://studio.example.test/cb").exitCode()).isZero();
        return jdbc.sql("SELECT client_id FROM oauth_client WHERE client_name = :n").param("n", name)
                .query(String.class).single();
    }

    private static void family(JdbcClient jdbc, String familyId, String clientId, String author, String scopes) {
        jdbc.sql("""
                INSERT INTO oauth_token_family (
                    family_id, client_id, author_id, resource_uri, granted_scopes, approved_by,
                    created_at, refreshed_at, expires_at
                ) VALUES (
                    :fid, :cid, :author, 'http://127.0.0.1:8765/mcp', :scopes, 'cli:ops',
                    CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP + INTERVAL '7' DAY
                )
                """).param("fid", familyId).param("cid", clientId).param("author", author).param("scopes", scopes)
                .update();
    }

    private static int audits(JdbcClient jdbc, String operation) {
        return jdbc.sql("SELECT COUNT(*) FROM owner_audit WHERE operation = :op").param("op", operation)
                .query(Integer.class).single();
    }
}
