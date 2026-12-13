// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.secret;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.springframework.boot.context.properties.source.ConfigurationPropertyName;
import org.springframework.boot.context.properties.source.ConfigurationPropertyName.Form;
import org.veridger.cli.ErrorCode;
import org.veridger.cli.FailureException;

/**
 * The folders of the secret directory, one per use, and the one place that says which secret belongs in which (least
 * privilege: a process puts only the folders it needs into its Spring {@code Environment}, so the MCP server never holds the
 * secrets of the admin web and the other way round). Spring Boot makes the names of the folders and files under a
 * configuration tree the name of the property (https://docs.spring.io/spring-boot/reference/features/external-config.html,
 * "Configuration Trees"), so each folder is imported as a tree of its own ({@code optional:configtree:<secrets>/<folder>/}) and
 * the secret directory itself is never imported.
 *
 * <p>The secrets are named by their property:
 *
 * <ul>
 * <li>{@link #COMMON}: {@code ledger.jdbc.password}, read by the MCP server, the admin web, {@code ledger-cli} and
 *     the migration tool.
 * <li>{@link #ADMIN}: {@code ledger.admin.token} and {@code ledger.admin.agent-token} (the admin token and the token of the
 *     agents that the admin web refuses) and the client secret of an OpenID Connect registration ({@code spring.security.oauth2.client.registration.<id>.client-secret}),
 *     read by the admin web only.
 * <li>{@link #MCP}: {@code ledger.mcp.token}, read by the MCP server and by {@code ledger-cli mcp-check}.
 * <li>{@link #TOOL}: {@code ledger.import.source.password} (the source database of an import), read by the migration tool only; no
 *     service reads it.
 * </ul>
 *
 * <p>The installer and the command line tool order the folders the same way ({@link #all()}); the key files of the attachments
 * are no secret of this directory and are kept outside every tree ({@code DeployLayout#attachmentKeyDirectory}).
 *
 * <p>The same table decides which option of a command line is refused ({@link #refusedOnCommandLine}): a secret is never
 * given as an option, so the names here are the one list of what a command line must not carry. The value of an option is
 * refused too when it is a JDBC URL with the password in it ({@link #carriesPassword}), whatever the option is called.
 */
public enum SecretFolder {

    /** Read by both services and by the tools. */
    COMMON("common"),
    /** Read by the admin web. */
    ADMIN("admin"),
    /** Read by the MCP server and {@code mcp-check}. */
    MCP("mcp"),
    /** Read by the migration tool only. */
    TOOL("tool");

    private static final String OIDC_PREFIX = "spring.security.oauth2.client.registration.";
    private static final String OIDC_SUFFIX = ".client-secret";

    /** The secrets that have a name of their own, with their folders; the registrations of OpenID Connect are by pattern. */
    private static final Map<String, SecretFolder> NAMED = Map.of(
            "ledger.jdbc.password", COMMON,
            "ledger.mcp.token", MCP,
            "ledger.import.source.password", TOOL,
            "ledger.admin.token", ADMIN,
            "ledger.admin.agent-token", ADMIN);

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

    private final String directory;

    SecretFolder(String directory) {
        this.directory = directory;
    }

    /** The name of the folder below the secret directory. */
    public String directory() {
        return directory;
    }

    /** Every folder, in the order the installer makes them. */
    public static List<SecretFolder> all() {
        return List.of(values());
    }

    /**
     * The folder of a secret.
     *
     * @throws FailureException UNKNOWN_SECRET_NAME when the name is none of the secrets of the product (a secret that no
     *         process reads is a mistake, so it is refused before anything is asked or written; the name is not echoed)
     */
    public static SecretFolder of(SecretName name) {
        String value = name.value();
        if (NAMED.containsKey(value)) {
            return NAMED.get(value);
        }
        if (value.startsWith(OIDC_PREFIX) && value.endsWith(OIDC_SUFFIX)
                && value.length() > OIDC_PREFIX.length() + OIDC_SUFFIX.length()) {
            return ADMIN;
        }
        throw new FailureException(ErrorCode.UNKNOWN_SECRET_NAME);
    }

    /**
     * The secret that an option of a command line names, or the setting that can carry one, written the way the product names
     * it (the value is never looked at). The option is compared as Spring Boot compares a property name
     * ({@link ConfigurationPropertyName#adapt} and its {@code equals}: case, dashes and other characters that are no letter or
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
        return NAMED.keySet().stream().filter(name -> Objects.equals(ConfigurationPropertyName.of(name), given)).findFirst();
    }

    /**
     * Whether a value is a JDBC URL that holds a password, so that the option it is given as must be refused whatever its name
     * (the value is only looked at, never kept or reported). A URL is one that starts with {@code jdbc:} in any case, and it holds
     * a password when
     *
     * <ul>
     * <li>a parameter is named {@code password} (any case, blanks around the name ignored; the name is compared exactly, so
     *     {@code passwordFile} and {@code passfile} are no password): the parameters of the form {@code ?name=value&name=value}
     *     (PostgreSQL, https://jdbc.postgresql.org/documentation/use/ "Connecting to the Database": {@code ?user=fred&password=secret}) and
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
