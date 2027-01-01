// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.commandline;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/**
 * and (ARC-035; defect): {@link SecretOptions#refusedOnCommandLine} is the one place that says which option
 * of a command line names a secret. It compares as Spring Boot compares a property name ({@code ConfigurationPropertyName}: case,
 * dashes and every character that is no letter or digit make no difference), so the spellings that Spring Boot binds to a secret are
 * found, and a name that only looks like a secret is not.
 */
@VeridgerKind("UNIT")
class SecretOptionsTest {

    private static final String OIDC = "spring.security.oauth2.client.registration.<id>.client-secret";

    static Stream<Arguments> named() {
        return Stream.of(
                Arguments.of("ledger.jdbc.password", "ledger.jdbc.password"),
                Arguments.of("ledger.mcp.token", "ledger.mcp.token"),
                Arguments.of("ledger.admin.token", "ledger.admin.token"),
                Arguments.of("ledger.admin.agent-token", "ledger.admin.agent-token"),
                Arguments.of("token", "token"),
                Arguments.of("ci-token", "ci-token"),
                Arguments.of("oidc-token", "oidc-token"),
                Arguments.of("veridger.ci.token", "VERIDGER_CI_TOKEN"),
                Arguments.of("veridger.oidc.token", "VERIDGER_OIDC_TOKEN"),
                Arguments.of("LEDGER.JDBC.PASSWORD", "ledger.jdbc.password"),
                Arguments.of("ledger.mcp.Token", "ledger.mcp.token"),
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

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6387")
    @ParameterizedTest(name = "[{index}] {0}")
    @MethodSource("named")
    @DisplayName("each secret of the product, in the spellings that Spring Boot binds to it, any OpenID Connect registration and the JSON of settings are found, and named the way the product names them")
    void secretsAreFoundInEverySpelling(String option, String name) {
        assertThat(SecretOptions.refusedOnCommandLine(option)).contains(name);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6388")
    @ParameterizedTest(name = "[{index}] {0}")
    @ValueSource(strings = { "ledger.secrets.home", "ledger.secrets.instance", "ledger.secrets.directory", "ledger.jdbc.url",
        "ledger.jdbc.username", "ledger.jdbc.pool-size", "ledger.mcp.allowed-hosts", "ledger.mcp.tokens", "ledger.mcp.token.x",
        "ledger.jdbc.passwords", "ledger.admin.driver-directory", "ledger.admin.agent", "ledger.import.source.username",
        "spring.security.oauth2.client.registration.google.client-id",
        "spring.security.oauth2.client.registration.client-secret", "spring.security.oauth2.client.registration",
        "spring.security.oauth2.client.provider.google.issuer-uri", "spring.security.oauth2.client.registration.google.scope",
        "spring.application", "spring.application.name", "spring.config.import", "debug", "trace", "x", "" })
    @DisplayName("an option that is no secret of the product (a path, an url, a user name, the client id of a registration, a name that only looks like a secret, the empty name) is not found")
    void plainOptionsAreNotFound(String option) {
        assertThat(SecretOptions.refusedOnCommandLine(option)).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6389")
    @ParameterizedTest(name = "[{index}] {0}")
    @ValueSource(strings = { "jdbc:postgresql://h/db?password=x", "jdbc:postgresql://h/db?user=a&PASSWORD=x",
        "jdbc:postgresql://h/db?user=a&Password=x&ssl=true", "JDBC:sqlserver://h:1433;databaseName=x;password=x",
        "  jdbc:postgresql://h/db?password=x  ", "jdbc:postgresql://h/db?%70assword=x", "jdbc:postgresql://h/db?pass%77ord=x",
        "jdbc:h2:mem:x;user=a; PassWord =x", "jdbc:derby:db;user=a;password=x", "jdbc:postgresql://h/db?password=",
        "jdbc:postgresql://u:p@h/db", "jdbc:postgresql://u:p@h", "jdbc:postgresql://u:p@h;x=y", "jdbc:postgresql://u:p@h?ssl=true",
        "jdbc:postgresql://u:p:q@h/db", "jdbc:postgresql://a:b@h1:5432,h2:5432/db", "jdbc:postgresql://u:p@h/db?password=y",
        "jdbc:postgresql://h/db?x=u:p@h", "jdbc:postgresql://h/db?mypassword=x", "jdbc:postgresql://h/db?sslpassword=x",
        "jdbc:postgresql://h/db?pass=x" })
    @DisplayName("a JDBC URL with a password is found: a parameter whose name ends like that of a password (any case, blanks ignored, URL decoded) after ? and & or after ;, or user:password@ up to the last at sign")
    void urlsWithAPasswordAreFound(String value) {
        assertThat(SecretOptions.carriesPassword(value)).isTrue();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6390")
    @ParameterizedTest(name = "[{index}] {0}")
    @ValueSource(strings = { "", "jdbc", "jdbc:", "jdbc:postgresql://h/db", "jdbc:postgresql://h/db?user=x&ssl=true",
        "jdbc:postgresql://h/db?passwordFile=/x", "jdbc:postgresql://h/db?passfile=/x", "jdbc:postgresql://h/db?user=x&Password",
        "jdbc:postgresql://h/db?passwordx=x", "jdbc:postgresql://h/db?pass%zzword=x",
        "jdbc:sqlserver://h;databaseName=x;user=a", "jdbc:postgresql://u@h/db", "jdbc:postgresql://u:@h/db",
        "jdbc:postgresql://[::1]:5432/db", "jdbc:h2:mem:x", "https://u:p@h/db?password=x",
        "postgresql://h/db?password=x", "password=x", "x" })
    @DisplayName("a value that holds no password is not found: a JDBC URL without one (passwordFile, passfile, a similar name, a name without a value, user without a password), a value that is no JDBC URL, an empty value")
    void valuesWithoutAPasswordAreNotFound(String value) {
        assertThat(SecretOptions.carriesPassword(value)).isFalse();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8693")
    @ParameterizedTest(name = "[{index}] {0}")
    @ValueSource(strings = {
        "jdbc:postgresql://user:my?secret@host:5432",
        "jdbc:postgresql://user:p@ss?foo@host:5432",
        "jdbc:postgresql://user:secret?foo=bar@host:5432?ssl=true",
        "jdbc:postgresql://user:p@ss/123@host:5432",
        "jdbc:postgresql://user:p@ss/123?foo=bar@host:5432",
        "jdbc:mysql://user:sec?ret@localhost:3306",
        "jdbc:mariadb://user:p?x@[::1]:3306",
        "jdbc:postgresql://user:p?a=1@host1:5432,host2:5432",
        "jdbc:oracle:thin:user/my?secret@(DESCRIPTION=(ADDRESS=(HOST=db)(PORT=1521)))",
        "jdbc:oracle:thin:user/p@ss/123@host:1521:orcl",
        "jdbc:oracle:thin:user/my?secret@host:1521:orcl",
        "jdbc:sqlserver://user:1234;a=1@host:1433;encrypt=true",
        "jdbc:postgresql://user:sec?ret@host:5432?password=other",
        "jdbc:postgresql://user:1234/a?b=x@host",
        "jdbc:postgresql://user:p@ss/x?y=1@host",
        "jdbc:sqlserver://user:1234;a=1@host",
        "JDBC:postgresql://user:my;secret@host/db"})
    @DisplayName("a password of the user information with a question mark, a slash, a semicolon or an at sign is found in a URL "
            + "of any driver")
    void aPasswordWithDelimitersIsFound(String value) {
        assertThat(SecretOptions.carriesPassword(value)).isTrue();
    }
}
