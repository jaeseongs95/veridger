// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.secret;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * I0131-08 (ARC-035; defect PG_LEDGER_MCP-I-0131): {@link SecretFolder#refusedOnCommandLine} is the one place that says which option
 * of a command line names a secret. It compares as Spring Boot compares a property name ({@code ConfigurationPropertyName}: case,
 * dashes and every character that is no letter or digit make no difference), so the spellings that Spring Boot binds to a secret are
 * found, and a name that only looks like a secret is not.
 */
class SecretFolderCommandLineTest {

    private static final String OIDC = "spring.security.oauth2.client.registration.<id>.client-secret";

    static Stream<Arguments> named() {
        return Stream.of(
                Arguments.of("ledger.jdbc.password", "ledger.jdbc.password"),
                Arguments.of("ledger.mcp.token", "ledger.mcp.token"),
                Arguments.of("ledger.import.source.password", "ledger.import.source.password"),
                Arguments.of("ledger.admin.token", "ledger.admin.token"),
                Arguments.of("ledger.admin.agent-token", "ledger.admin.agent-token"),
                Arguments.of("LEDGER.JDBC.PASSWORD", "ledger.jdbc.password"),
                Arguments.of("ledger.mcp.Token", "ledger.mcp.token"),
                Arguments.of("ledger.import.source.pass-word", "ledger.import.source.password"),
                Arguments.of("ledger.admin.agentToken", "ledger.admin.agent-token"),
                Arguments.of("ledger.admin.agent_token", "ledger.admin.agent-token"),
                Arguments.of("ledger.admin.AGENT-TOKEN", "ledger.admin.agent-token"),
                Arguments.of("spring.security.oauth2.client.registration.google.client-secret", OIDC),
                Arguments.of("spring.security.oauth2.client.registration.second.client-secret", OIDC),
                Arguments.of("spring.security.oauth2.client.registration.my-idp.clientSecret", OIDC),
                Arguments.of("spring.security.oauth2.client.registration[google].client-secret", OIDC),
                Arguments.of("Spring.Security.OAuth2.Client.Registration.Second.CLIENT_SECRET", OIDC),
                Arguments.of("spring.security.oauth2.client.registration.a.b.client-secret", OIDC),
                Arguments.of("spring.application.json", "spring.application.json"),
                Arguments.of("Spring.Application.JSON", "spring.application.json"));
    }

    @ParameterizedTest(name = "[{index}] {0}")
    @MethodSource("named")
    @DisplayName("I0131-08 each secret of the product, in the spellings that Spring Boot binds to it, any OpenID Connect registration and the JSON of settings are found, and named the way the product names them")
    void secretsAreFoundInEverySpelling(String option, String name) {
        assertThat(SecretFolder.refusedOnCommandLine(option)).contains(name);
    }

    @ParameterizedTest(name = "[{index}] {0}")
    @ValueSource(strings = { "ledger.secrets.home", "ledger.secrets.instance", "ledger.secrets.directory", "ledger.jdbc.url",
        "ledger.jdbc.username", "ledger.jdbc.pool-size", "ledger.mcp.allowed-hosts", "ledger.mcp.tokens", "ledger.mcp.token.x",
        "ledger.jdbc.passwords", "ledger.admin.driver-directory", "ledger.admin.agent", "ledger.import.source.username",
        "spring.security.oauth2.client.registration.google.client-id",
        "spring.security.oauth2.client.registration.client-secret", "spring.security.oauth2.client.registration",
        "spring.security.oauth2.client.provider.google.issuer-uri", "spring.security.oauth2.client.registration.google.scope",
        "spring.application", "spring.application.name", "spring.config.import", "debug", "trace", "x", "" })
    @DisplayName("I0131-08 an option that is no secret of the product (a path, an url, a user name, the client id of a registration, a name that only looks like a secret, the empty name) is not found")
    void plainOptionsAreNotFound(String option) {
        assertThat(SecretFolder.refusedOnCommandLine(option)).isEmpty();
    }
}
