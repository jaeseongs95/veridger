// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.seed;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Map;
import java.util.Properties;

/**
 * The one place that opens the H2 file of the bundle. The driver is created here and asked to connect; it is not registered
 * with {@code java.sql.DriverManager}, so no other code of the process can reach it by a URL, and the product never has a
 * ledger database in H2 (the registration of a driver refuses H2, see {@code EmbeddedDatabaseRefusal}).
 */
final class SeedDatabase {

    /** The file ends with this; H2 is given the name without it. */
    private static final String SUFFIX = ".mv.db";
    private static final String SCHEME = "jdbc:h2:file:";

    private SeedDatabase() {
    }

    /**
     * Opens the H2 bundle file at {@code file} with explicit connection {@code options}.
     *
     * <p>The absolute path is rejected before invoking the H2 driver if it is a UNC/device path or contains a semicolon
     * ({@code ;}, H2's URL option delimiter) or any control character, and connection options are passed through
     * {@link Properties} rather than concatenated onto the JDBC URL string.
     *
     * @param file    the bundle file ({@code <name>.mv.db})
     * @param options H2 connection settings passed via {@link Properties}
     */
    static Connection open(Path file, Map<String, String> options) throws SQLException {
        if (file == null || options == null) {
            throw new SQLException("the seed bundle file path and options must not be null");
        }
        // The path is cut with the Path API, not by string edits of its text. H2 reads the platform separator of the file
        // system path itself (its file layer accepts the separators of the platform), so no separator is rewritten here.
        Path absolute = validateBundlePath(file);
        Path last = absolute.getFileName();
        if (last == null || !last.toString().endsWith(SUFFIX) || last.toString().length() <= SUFFIX.length()) {
            throw new SQLException("the seed bundle file must end with " + SUFFIX + ": " + file);
        }
        String leaf = last.toString();
        Path stem = absolute.resolveSibling(leaf.substring(0, leaf.length() - SUFFIX.length()));
        Properties properties = toProperties(options);
        String url = SCHEME + stem;
        Connection connection = new org.h2.Driver().connect(url, properties);
        if (connection == null) {
            throw new SQLException("the H2 driver does not accept the seed bundle URL");
        }
        return connection;
    }

    private static Path validateBundlePath(Path file) throws SQLException {
        String rawText = file.toString();
        if (isUncOrDevicePrefix(rawText)) {
            throw new SQLException("the seed bundle file must be on a local file system: " + file);
        }
        if (hasDelimiterOrControl(rawText)) {
            throw new SQLException("the seed bundle file path must not contain ';' or control characters: " + file);
        }
        Path absolute = file.toAbsolutePath().normalize();
        String absoluteText = absolute.toString();
        if (isUncOrDevicePrefix(absoluteText) || hasDelimiterOrControl(absoluteText)) {
            throw new SQLException("the seed bundle file path is unsafe: " + file);
        }
        return absolute;
    }

    private static Properties toProperties(Map<String, String> options) throws SQLException {
        Properties properties = new Properties();
        for (Map.Entry<String, String> entry : options.entrySet()) {
            String key = entry.getKey();
            String value = entry.getValue();
            if (isInvalidOptionToken(key) || isInvalidOptionToken(value)) {
                throw new SQLException("invalid H2 connection option");
            }
            properties.setProperty(key, value);
        }
        return properties;
    }

    private static boolean isInvalidOptionToken(String token) {
        return token == null || token.isBlank() || hasDelimiterOrControl(token);
    }

    static boolean isUncOrDevicePrefix(String pathText) {
        return pathText.startsWith("\\\\")
                || pathText.startsWith("//")
                || pathText.startsWith("\\/")
                || pathText.startsWith("/\\");
    }

    static boolean hasDelimiterOrControl(String text) {
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == ';' || Character.isISOControl(c)) {
                return true;
            }
        }
        return false;
    }
}
