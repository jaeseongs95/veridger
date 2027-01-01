// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.commandline;

import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.springframework.boot.context.properties.source.ConfigurationPropertyName;
import org.springframework.boot.context.properties.source.ConfigurationPropertyName.Form;
import org.veridger.domain.value.JdbcUrlSecrets;

/**
 * What a command line must not carry: a secret of the product given as an option ({@link #refusedOnCommandLine}), and a JDBC URL with
 * the password in it, whatever the option is called ({@link #carriesPassword}). The names here are the one list of the secrets.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class SecretOptions {

    /** The secrets that have a name of their own; the client secrets of OpenID Connect registrations are by pattern. */
    public static final String JDBC_PASSWORD = "ledger.jdbc.password";
    public static final String MCP_TOKEN = "ledger.mcp.token";
    public static final String ADMIN_TOKEN = "ledger.admin.token";
    public static final String AGENT_TOKEN = "ledger.admin.agent-token";
    public static final String OIDC_PREFIX = "spring.security.oauth2.client.registration.";
    public static final String OIDC_SUFFIX = ".client-secret";

    private static final Set<String> NAMED = Set.of(JDBC_PASSWORD, MCP_TOKEN, ADMIN_TOKEN, AGENT_TOKEN);

    /**
     * The setting that Spring Boot reads a whole JSON object of settings from
     * ({@code SpringApplicationJsonEnvironmentPostProcessor.SPRING_APPLICATION_JSON_PROPERTY}): it can carry every secret
     * above under its key, and no part of the product uses it.
     */
    private static final ConfigurationPropertyName JSON_SETTINGS = ConfigurationPropertyName.of("spring.application.json");
    private static final ConfigurationPropertyName OIDC_REGISTRATIONS = ConfigurationPropertyName
            .of("spring.security.oauth2.client.registration");
    private static final Map<ConfigurationPropertyName, String> CLI_ONLY_SECRETS = Map.of(
            ConfigurationPropertyName.of("token"), "token",
            ConfigurationPropertyName.of("ci-token"), "ci-token",
            ConfigurationPropertyName.of("oidc-token"), "oidc-token",
            ConfigurationPropertyName.of("veridger.ci.token"), "VERIDGER_CI_TOKEN",
            ConfigurationPropertyName.of("veridger.oidc.token"), "VERIDGER_OIDC_TOKEN");
    /** The last element of the key of a client secret, in the uniform form of Spring Boot (lower case, no dash). */
    private static final String OIDC_SECRET_ELEMENT = "clientsecret";

    /**
     * The secret that an option of a command line names, or the setting that can carry one, written the way the product names
     * it (the value is never looked at). The option is compared as Spring Boot compares a property name
     * ({@link ConfigurationPropertyName#adapt(CharSequence, char)} and its {@code equals}: case, dashes and other characters that are no letter or
     * digit make no difference), so every spelling that Spring Boot binds to the secret is found, not only the one written
     * in the documentation. A name of an OpenID Connect registration is found for any registration id.
     *
     * @param option the name of an option as {@code ApplicationArguments#getOptionNames} gives it, without the dashes
     * @return the name of the secret ({@code spring.security.oauth2.client.registration.<id>.client-secret} for a client
     *         secret) or {@code spring.application.json}; empty when the option is none of them (for example
     *         {@code ledger.secrets.home}, a path)
     */
    public static Optional<String> refusedOnCommandLine(String option) {
        ConfigurationPropertyName given = ConfigurationPropertyName.adapt(option, '.');
        if (JSON_SETTINGS.equals(given)) {
            return Optional.of(JSON_SETTINGS.toString());
        }
        String cliOnlySecret = CLI_ONLY_SECRETS.get(given);
        if (cliOnlySecret != null) {
            return Optional.of(cliOnlySecret);
        }
        if (OIDC_REGISTRATIONS.isAncestorOf(given) && given.getNumberOfElements() > OIDC_REGISTRATIONS.getNumberOfElements() + 1
                && OIDC_SECRET_ELEMENT.equals(given.getLastElement(Form.UNIFORM))) {
            return Optional.of(OIDC_PREFIX + "<id>" + OIDC_SUFFIX);
        }
        return NAMED.stream().filter(name -> Objects.equals(ConfigurationPropertyName.of(name), given)).findFirst();
    }

    /**
     * Whether a value is a JDBC URL that holds a password, so that the option it is given as must be refused whatever its name
     * (the value is only looked at, never kept or reported). What a password is in a URL is read by {@link JdbcUrlSecrets}, which
     * masks the same parts where a URL is shown.
     */
    public static boolean carriesPassword(String value) {
        return JdbcUrlSecrets.carriesPassword(value);
    }
}
