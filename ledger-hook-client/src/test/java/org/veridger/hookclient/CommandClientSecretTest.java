// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hookclient;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/**
 * Which command lines the resident program runs, and which of them it hands to ledger-cli, which looks for the secrets in them
 * itself.
 */
@VeridgerKind("UNIT")
class CommandClientSecretTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8411")
    @ParameterizedTest
    @ValueSource(strings = {"--token=x", "--tok-en=x", "--TO_KEN=x", "--Ci-Token=x", "--oidc_token=x", "--ledger-mcp.token=x",
        "--url=jdbc:postgresql://h/d?password=x"})
    @DisplayName("an option that Spring Boot binds to a token, in any spelling that it binds, may hold a secret")
    void everySpellingOfATokenMayHoldASecret(String option) {
        assertThat(CommandClient.mayHoldSecret("mcp-check", option)).isTrue();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8412")
    @ParameterizedTest
    @ValueSource(strings = {"--help", "--file-list=a.txt", "--operation-key=k-1", "plain"})
    @DisplayName("an option without a dot or a token in its name and without a JDBC URL holds none")
    void otherOptionsHoldNone(String option) {
        assertThat(CommandClient.mayHoldSecret("attachments-upload", option)).isFalse();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-NEWC02")
    @Test
    @DisplayName("after -- a word is an operand: it asks for no help, names no option that may hold a secret, and the first operand names the command")
    void aWordAfterTheEndOfTheOptionsIsAnOperand() {
        assertThat(CommandClient.takes("attachments-prepare", "--", "--help")).isTrue();
        assertThat(CommandClient.takes("--", "--unknown", "attachments-prepare", "a.txt")).isFalse();
        assertThat(CommandClient.takes("--", "attachments-prepare", "a.txt")).isTrue();
        assertThat(CommandClient.takes("tests-migrate", "--", "export")).isFalse();
        assertThat(CommandClient.mayHoldSecret("attachments-prepare", "--", "--token=x")).isFalse();
    }
}
