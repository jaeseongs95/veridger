// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.driver;

import java.io.IOException;
import java.net.URLClassLoader;
import java.nio.file.Path;
import java.sql.Driver;
import java.sql.SQLException;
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
    /**
     * What stands before the password of a user name: {@code //user:password@host}, or
     * {@code jdbc:oracle:thin:user/password@host}. A {@code [} after the slashes is an IPv6 host, not a user name.
     */
    private static final Pattern USER_BEFORE_PASSWORD = Pattern.compile("//(?!\\[)[^/:;?]*+:|^jdbc:[^/@]*:[^/@:]++/");
    /** What follows the colon when it is the one of {@code //host:port} and not of {@code //user:password}. */
    private static final Pattern PORT = Pattern.compile("\\d{1,5}+(?=[/;,]|$)");
    /**
     * The start of the query or of the properties of the URL; an {@code @} behind it belongs to a parameter. A {@code &} never
     * starts them.
     */
    private static final Pattern PARAMETER_START = Pattern.compile("[?;]\\s*+[\\w.-]++\\s*+=");
    /** The forms whose properties follow the host and port with a {@code ;} and never have user information before the host. */
    private static final Pattern PROPERTIES_BEHIND_PORT = Pattern.compile("(?i)jdbc:(?:sqlserver|jtds:[a-z]+):");
    private static final String MASK = "***";

    @Getter
    private final Driver driver;
    private final URLClassLoader loader;
    private final Path privateCopy;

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
        // the user info first: a password there may look like a parameter
        return maskPasswordParameters(maskUserInfo(url));
    }

    /**
     * Masks all that stands between the user name and the host. The password may hold any character, also an {@code @}, a slash,
     * a {@code ?} or a {@code ;}, so it ends at the {@code @} before the host. That is the last {@code @} that a path follows
     * ({@code @host/db}, {@code @//host:1521/service}) before the query or the properties start; when no {@code @} has a path
     * behind it, it is the last {@code @} before the parameters. Where the two readings of a URL cannot be told apart, more is
     * hidden rather than a password shown.
     */
    private static String maskUserInfo(String url) {
        Matcher user = USER_BEFORE_PASSWORD.matcher(url);
        if (!user.find()) {
            return url;
        }
        int password = user.end();
        int first = url.indexOf('@', password);
        if (first < 0) {
            return url;
        }
        int beforeHost = beforePath(url, password);
        if (beforeHost >= 0) {
            return url.substring(0, password) + MASK + url.substring(beforeHost);
        }
        int limit = parametersAfter(url, user.start(), password, first);
        int last = url.lastIndexOf('@', limit - 1);
        return last < password ? url : url.substring(0, password) + MASK + url.substring(last);
    }

    /**
     * The last {@code @} from {@code from} on that a slash follows before the next {@code ?} or {@code ;}: the end of the user
     * information of a URL whose host has a path behind it; -1 when there is none. One pass from the end, for a URL of any length.
     */
    private static int beforePath(String url, int from) {
        boolean path = false;
        for (int at = url.length() - 1; at >= from; at--) {
            char c = url.charAt(at);
            if (c == '?' || c == ';') {
                path = false;
            } else if (c == '/') {
                path = true;
            } else if (c == '@' && path) {
                return at;
            }
        }
        return -1;
    }

    /**
     * Where the parameters of a URL without a path behind its host start; the length of the URL when it has none. Only SQL Server
     * and jTDS put properties with {@code ;} right behind the port; in the other forms a {@code ;} before a path is a character of
     * the password, and only a {@code ?} starts the query.
     */
    private static int parametersAfter(String url, int userStart, int password, int first) {
        if (PROPERTIES_BEHIND_PORT.matcher(url).lookingAt()) {
            boolean port = url.startsWith("//", userStart) && PORT.matcher(url).region(password, url.length()).lookingAt();
            int from = port ? password : url.indexOf('/', first);
            Matcher parameter = PARAMETER_START.matcher(url);
            return from >= 0 && parameter.find(from) ? parameter.start() : url.length();
        }
        int query = url.indexOf('?', password);
        return query < 0 ? url.length() : query;
    }

    private static String maskPasswordParameters(String url) {
        Matcher parameter = PASSWORD_PARAMETER.matcher(url);
        StringBuilder shown = new StringBuilder(url.length());
        int copied = 0;
        while (parameter.find(copied)) {
            shown.append(url, copied, parameter.end()).append(MASK);
            copied = valueEnd(url, parameter.end(), delimiter(url, parameter.start()));
        }
        return shown.append(url, copied, url.length()).toString();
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
