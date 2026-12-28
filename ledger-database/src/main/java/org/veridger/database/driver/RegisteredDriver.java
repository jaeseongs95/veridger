// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.driver;

import java.io.IOException;
import java.net.URLClassLoader;
import java.nio.file.Path;
import java.sql.Driver;
import java.sql.SQLException;
import java.util.List;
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
    /**
     * A password parameter: its value ends at the next {@code &} or {@code ;}, or, written in braces as SQL Server allows, at the
     * closing brace (two closing braces stand for one inside), so a {@code ;} inside the braces is part of the password.
     */
    private static final Pattern PASSWORD_PARAMETER = Pattern.compile("(?i)((?:password|passwd|pwd)\\s*=\\s*)(?:\\{[^}]*+(?:}}[^}]*+)*+}?|[^&;]*)");
    /**
     * What stands between a user name and the host: {@code //user:password@host}, or {@code jdbc:oracle:thin:user/password@host}. The
     * password may hold an {@code @} or a slash of its own, so it ends at the last {@code @} of the URL.
     */
    private static final Pattern USER_INFO = Pattern.compile("(?s)(//[^/:]*:|^jdbc:[^/@]*:[^/@:]+/).*@");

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
        String withoutParameter = PASSWORD_PARAMETER.matcher(url).replaceAll("$1***");
        return USER_INFO.matcher(withoutParameter).replaceAll("$1***@");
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
