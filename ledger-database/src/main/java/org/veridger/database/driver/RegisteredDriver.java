// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.driver;

import java.io.IOException;
import java.net.URLClassLoader;
import java.nio.file.Path;
import java.sql.Driver;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.veridger.domain.error.ErrorPhrase;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;
import org.veridger.domain.value.JdbcUserInfo;

/**
 * A driver instance loaded from the registered jar, with the class loader that holds it. The classes come from a
 * private copy of the jar that {@link DriverLoader} made (the registered file is not held open, so it can be deleted or
 * replaced at any time, also on Windows, without changing what runs). Closing the driver closes the class loader and
 * then deletes the private copy. The driver is never registered with {@code java.sql.DriverManager} by this code.
 */
@Slf4j
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
public final class RegisteredDriver implements AutoCloseable {
    /** The name and the equals sign of a password parameter; {@link #valueEnd} finds where its value ends. */
    private static final Pattern PASSWORD_PARAMETER = Pattern.compile("(?i)(?:password|passwd|pwd)\\s*+=\\s*+");
    private static final String MASK = "***";

    @Getter
    private final Driver driver;
    private final URLClassLoader loader;
    private final Path privateCopy;

    /** The factory of the type: {@link DriverLoader} makes one for each jar that it loads, the container none. */
    static RegisteredDriver of(Driver driver, URLClassLoader loader, Path privateCopy) {
        return new RegisteredDriver(driver, loader, privateCopy);
    }

    /** Fails with DRIVER_INVALID unless the driver accepts {@code url}; the URL in the message has no password. */
    public void requireAccepts(@Nullable String url) {
        try {
            if (url != null && driver.acceptsURL(url)) {
                return;
            }
        } catch (SQLException e) {
            throw new InfrastructureException(InfrastructureCode.DRIVER_INVALID,
                    List.of(ErrorPhrase.DRIVER_URL_UNREADABLE.text(sanitize(url))), e);
        }
        throw new InfrastructureException(InfrastructureCode.DRIVER_INVALID,
                List.of(ErrorPhrase.DRIVER_URL_REFUSED.text(sanitize(url))));
    }

    /** The URL without any password. */
    public static String sanitize(@Nullable String url) {
        if (url == null) {
            return "(none)";
        }
        // both are looked for in the URL as given: a text can read as user information and as a parameter at once
        List<JdbcUserInfo.Span> secrets = new ArrayList<>(passwordParameters(url));
        JdbcUserInfo.password(url).ifPresent(secrets::add);
        secrets.sort(Comparator.comparingInt(JdbcUserInfo.Span::from));
        StringBuilder shown = new StringBuilder(url.length());
        int copied = 0;
        for (JdbcUserInfo.Span secret : secrets) {
            // one that begins inside what is already masked only makes the masked part longer
            if (secret.from() > copied) {
                shown.append(url, copied, secret.from()).append(MASK);
            }
            copied = Math.max(copied, secret.to());
        }
        return shown.append(url, copied, url.length()).toString();
    }

    private static List<JdbcUserInfo.Span> passwordParameters(String url) {
        Matcher parameter = PASSWORD_PARAMETER.matcher(url);
        List<JdbcUserInfo.Span> values = new ArrayList<>();
        int searched = 0;
        while (parameter.find(searched)) {
            searched = valueEnd(url, parameter.end(), delimiter(url, parameter.start()));
            values.add(new JdbcUserInfo.Span(parameter.end(), searched));
        }
        return values;
    }

    /**
     * What ends the value of the parameter whose name is at {@code name}: {@code &} for a parameter of a query, which a
     * {@code ?} or {@code &} introduces, else {@code ;} as between properties. The other of the two is part of the password.
     */
    private static char delimiter(String url, int name) {
        int before = name - 1;
        // the name found may be the end of a longer one, such as trustStorePassword
        while (before >= 0 && (Character.isLetterOrDigit(url.charAt(before)) || "_.- ".indexOf(url.charAt(before)) >= 0)) {
            before--;
        }
        return before >= 0 && (url.charAt(before) == '?' || url.charAt(before) == '&') ? '&' : ';';
    }

    /**
     * Where the value that starts at {@code start} ends: at the next {@code delimiter}. In a value that starts with a brace, as
     * SQL Server allows, a delimiter between braces is part of the password, and so is all that follows the closing brace up to
     * the delimiter.
     */
    private static int valueEnd(String url, int start, char delimiter) {
        boolean braced = url.startsWith("{", start);
        int at = start;
        while (at < url.length() && url.charAt(at) != delimiter) {
            at = braced && url.charAt(at) == '{' ? afterBraces(url, at) : at + 1;
        }
        return at;
    }

    /** Behind the closing brace of the group at {@code open} (two closing braces stand for one inside), or the end. */
    private static int afterBraces(String url, int open) {
        int close = url.indexOf('}', open + 1);
        while (close >= 0 && url.startsWith("}", close + 1)) {
            close = url.indexOf('}', close + 2);
        }
        return close < 0 ? url.length() : close + 1;
    }

    @Override
    public void close() {
        try {
            loader.close();
        } catch (IOException e) {
            LOG.warn("cannot close the driver class loader", e);
        }
        DriverLoader.deleteCopy(privateCopy);
    }
}
