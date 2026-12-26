// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.commandline;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.springframework.boot.context.properties.source.ConfigurationPropertyName;
import org.springframework.boot.context.properties.source.ConfigurationPropertyName.Form;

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

    private static final String JDBC_SCHEME = "jdbc:";
    private static final String PASSWORD_PARAMETER = "password";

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
     * (the value is only looked at, never kept or reported). A URL is one that starts with {@code jdbc:} in any case, and it holds
     * a password when
     *
     * <ul>
     * <li>a parameter is named {@code password} (any case, blanks around the name ignored; the name is compared exactly, so
     *     {@code passwordFile} and {@code passfile} are no password): the parameters of the form {@code ?name=value&name=value}
     *     (PostgreSQL, <a href="https://jdbc.postgresql.org/documentation/use/">PostgreSQL JDBC documentation</a> "Connecting to the Database": {@code ?user=fred&password=secret}) and
     *     of the form {@code ;name=value;name=value} (SQL Server, {@code ;user=...;password=...}, and Derby and H2 in the same
     *     form) are both read, the name is read after URL decoding;
     * <li>the part after {@code //} up to the next {@code /}, {@code ?} or {@code ;} has user information with a password,
     *     {@code user:password@host}.
     * </ul>
     */
    public static boolean carriesPassword(String value) {
        String url = value.strip();
        return url.regionMatches(true, 0, JDBC_SCHEME, 0, JDBC_SCHEME.length())
                && (hasPasswordParameter(url) || hasPasswordInUserInfo(url));
    }

    /** The first part is the URL up to its first parameter; each other part is {@code name=value}. */
    private static boolean hasPasswordParameter(String url) {
        String[] parts = url.split("[?&;]");
        for (int i = 1; i < parts.length; i++) {
            int equals = parts[i].indexOf('=');
            if (equals >= 0 && PASSWORD_PARAMETER.equalsIgnoreCase(decoded(parts[i].substring(0, equals)).strip())) {
                return true;
            }
        }
        return false;
    }

    private static String decoded(String name) {
        try {
            return URLDecoder.decode(name, StandardCharsets.UTF_8);
        } catch (IllegalArgumentException malformedEscape) {
            // not a name that a driver can decode either: it is compared as written
            return name;
        }
    }

    private static boolean hasPasswordInUserInfo(String url) {
        int slashes = url.indexOf("//");
        if (slashes < 0) {
            return false;
        }
        String rest = url.substring(slashes + 2);
        int end = rest.length();
        for (char delimiter : new char[] { '/', '?', ';' }) {
            int at = rest.indexOf(delimiter);
            end = at < 0 ? end : Math.min(end, at);
        }
        String authority = rest.substring(0, end);
        int at = authority.lastIndexOf('@');
        if (at < 0) {
            return false;
        }
        String userInfo = authority.substring(0, at);
        int colon = userInfo.indexOf(':');
        return colon >= 0 && colon < userInfo.length() - 1;
    }
}
