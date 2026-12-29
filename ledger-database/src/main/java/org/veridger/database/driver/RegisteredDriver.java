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
    private static final Pattern PORT = Pattern.compile("\\d{0,5}+(?=[/?;,]|$)");
    /** The start of a parameter of the URL; an {@code @} behind it belongs to the parameter. */
    private static final Pattern PARAMETER_START = Pattern.compile("[?;&]\\s*+[\\w.-]++\\s*+=");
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
     * Masks the password between the user name and the host. It may hold an {@code @} or a slash of its own, so it ends at the
     * last {@code @} before the parameters of the URL.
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
        // behind a port, only an @ before the parameters makes it a password that starts with digits
        boolean port = url.startsWith("//", user.start()) && PORT.matcher(url).region(password, url.length()).lookingAt();
        Matcher parameter = PARAMETER_START.matcher(url);
        int limit = parameter.find(port ? password : first) ? parameter.start() : url.length();
        int last = url.lastIndexOf('@', limit - 1);
        return last < password ? url : url.substring(0, password) + MASK + url.substring(last);
    }

    private static String maskPasswordParameters(String url) {
        Matcher parameter = PASSWORD_PARAMETER.matcher(url);
        StringBuilder shown = new StringBuilder(url.length());
        int copied = 0;
        while (parameter.find(copied)) {
            shown.append(url, copied, parameter.end()).append(MASK);
            copied = valueEnd(url, parameter.end());
        }
        return shown.append(url, copied, url.length()).toString();
    }

    /**
     * Where the value that starts at {@code start} ends: at the next {@code &} or {@code ;}. In a value that starts with a
     * brace, as SQL Server allows, a {@code &} or {@code ;} between braces is part of the password, and so is all that follows
     * the closing brace up to the delimiter.
     */
    private static int valueEnd(String url, int start) {
        boolean braced = url.startsWith("{", start);
        int at = start;
        while (at < url.length() && url.charAt(at) != '&' && url.charAt(at) != ';') {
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
