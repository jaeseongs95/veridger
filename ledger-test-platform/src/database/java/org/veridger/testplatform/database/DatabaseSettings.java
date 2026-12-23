// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.testplatform.database;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.Optional;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * Where the tests find the test PostgreSQL instance: system properties of the test JVM that the build passes in from Gradle properties
 * (veridger.database-tests). The two password file properties carry the PATH of a one-line file, never a password; a password is read
 * here and only ever handed to a connection pool, and no message, log line or exception text holds it.
 *
 * @param url               JDBC URL of the base database of the tests ({@code ledger.test.jdbc-url}); the template and the clones are
 *                          databases next to it, named after it
 * @param user              the owner account of that database, which may create databases ({@code ledger.test.jdbc-user})
 * @param appUser           the least-privilege application account ({@code ledger.test.app-user})
 * @param ownerPasswordFile path of the password file of the owner, or {@code null}: then the driver reads the pass file of the user
 * @param appPasswordFile   the same for the application account
 */
public record DatabaseSettings(String url, String user, String appUser, @Nullable String ownerPasswordFile,
        @Nullable String appPasswordFile) {

    public static final String URL_PROPERTY = "ledger.test.jdbc-url";
    public static final String USER_PROPERTY = "ledger.test.jdbc-user";
    public static final String APP_USER_PROPERTY = "ledger.test.app-user";
    public static final String OWNER_PASSWORD_FILE_PROPERTY = "ledger.test.jdbc-password-file";
    public static final String APP_PASSWORD_FILE_PROPERTY = "ledger.test.app-password-file";

    /** jdbc:postgresql://host[:port]/database[?parameters]: the database is the part that a clone replaces. */
    private static final Pattern POSTGRES_URL = Pattern.compile("(jdbc:postgresql://[^/?]+/)([^/?]+)(\\?.*)?");
    /** A database name that needs no quoting: the base name and every name made from it. */
    static final Pattern PLAIN_NAME = Pattern.compile("[a-z][a-z0-9_]{0,62}");
    private static final Pattern ACCOUNT = Pattern.compile("[A-Za-z][A-Za-z0-9_]{0,62}");

    public DatabaseSettings {
        Matcher matcher = POSTGRES_URL.matcher(url);
        if (!matcher.matches() || !PLAIN_NAME.matcher(matcher.group(2)).matches()) {
            throw new IllegalStateException("the test property " + URL_PROPERTY + " must be a PostgreSQL JDBC URL whose database name is "
                    + "lower case letters, digits and underscores: " + url);
        }
        if (!ACCOUNT.matcher(user).matches() || !ACCOUNT.matcher(appUser).matches()) {
            throw new IllegalStateException("the test properties " + USER_PROPERTY + " and " + APP_USER_PROPERTY
                    + " must be plain account names");
        }
    }

    /** The settings of the running test JVM. A missing property is a build error and fails with its name. */
    public static DatabaseSettings fromSystemProperties() {
        return from(System::getProperty);
    }

    /** The settings read through {@code properties} (the system properties, or a map of a test). */
    public static DatabaseSettings from(Function<String, @Nullable String> properties) {
        return new DatabaseSettings(required(properties, URL_PROPERTY), required(properties, USER_PROPERTY),
                required(properties, APP_USER_PROPERTY), optional(properties, OWNER_PASSWORD_FILE_PROPERTY),
                optional(properties, APP_PASSWORD_FILE_PROPERTY));
    }

    /** The name of the base database (the last segment of the URL). */
    public String baseDatabase() {
        return urlParts().group(2);
    }

    private Matcher urlParts() {
        Matcher matcher = POSTGRES_URL.matcher(url);
        if (!matcher.matches()) {
            throw new IllegalStateException("not a PostgreSQL URL of a database: " + url);
        }
        return matcher;
    }

    /** The URL of another database of the same instance, with the parameters of the base URL. */
    public String urlOf(String database) {
        if (!PLAIN_NAME.matcher(database).matches()) {
            throw new IllegalArgumentException("not a plain database name: " + database);
        }
        Matcher matcher = urlParts();
        return matcher.group(1) + database + (matcher.group(3) == null ? "" : matcher.group(3));
    }

    /** The password of the owner account; empty when no password file is set (the driver then uses the pass file of the user). */
    public Optional<String> ownerPassword() {
        return read(OWNER_PASSWORD_FILE_PROPERTY, ownerPasswordFile);
    }

    /** The password of the application account; empty when no password file is set. */
    public Optional<String> appPassword() {
        return read(APP_PASSWORD_FILE_PROPERTY, appPasswordFile);
    }

    /** The paths are settings, the passwords are not here at all; neither is printed. */
    @Override
    public String toString() {
        return "DatabaseSettings[url=" + url + ", user=" + user + ", appUser=" + appUser + "]";
    }

    /**
     * The first line of the file at {@code path} (UTF-8, without its line break), or empty when {@code path} is null.
     *
     * @throws IllegalStateException naming the property and the path (never the content) when the file is missing, unreadable or empty
     */
    static Optional<String> read(String property, @Nullable String path) {
        if (path == null) {
            return Optional.empty();
        }
        String text;
        try {
            text = Files.readString(Path.of(path), StandardCharsets.UTF_8);
        } catch (NoSuchFileException e) {
            throw new IllegalStateException("the password file of the test property " + property + " does not exist: " + path, e);
        } catch (IOException e) {
            throw new UncheckedIOException("the password file of the test property " + property + " cannot be read: " + path, e);
        }
        int end = text.indexOf('\n');
        String line = end < 0 ? text : text.substring(0, end);
        if (line.endsWith("\r")) {
            line = line.substring(0, line.length() - 1);
        }
        if (line.isEmpty()) {
            throw new IllegalStateException("the password file of the test property " + property + " is empty: " + path);
        }
        return Optional.of(line);
    }

    private static String required(Function<String, @Nullable String> properties, String name) {
        String value = properties.apply(name);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException("the test property " + name + " is not set (the build passes it to the test JVM of a module "
                    + "that applies veridger.database-tests)");
        }
        return value;
    }

    private static @Nullable String optional(Function<String, @Nullable String> properties, String name) {
        String value = properties.apply(name);
        return value == null || value.isBlank() ? null : value;
    }
}
