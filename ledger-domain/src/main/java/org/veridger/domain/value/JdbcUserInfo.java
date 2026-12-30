// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.value;

import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;

/**
 * Where the password of the user information of a JDBC URL stands. The one rule for showing a URL and for refusing one on a
 * command line: the password starts behind the user name, at the first colon after the first {@code //}
 * ({@code //user:password@host}) or at the slash of {@code jdbc:oracle:thin:user/password@host}, and ends at the last {@code @}
 * of the URL. The password may hold any character, also an {@code @}, a slash, a {@code ?} or a {@code ;}, so no such character
 * ends it. A URL without a password can look the same (a port before the path, an {@code @} in a parameter); then it is read as
 * one with a password.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class JdbcUserInfo {

    /** The part of a URL from {@code from} up to, not including, {@code to}. */
    public record Span(int from, int to) {
    }

    /** A {@code [} after the slashes is an IPv6 host, not a user name. */
    private static final Pattern USER_BEFORE_PASSWORD = Pattern
            .compile("(?i)^[^/]*+//(?!\\[)[^:]*+:|^jdbc:[^/@]*:[^/@:]++/");

    /** The password of the user information of {@code url}, empty for {@code user:@host}; absent when there is none. */
    public static Optional<Span> password(String url) {
        Matcher user = USER_BEFORE_PASSWORD.matcher(url);
        if (!user.find()) {
            return Optional.empty();
        }
        int last = url.lastIndexOf('@');
        return last < user.end() ? Optional.empty() : Optional.of(new Span(user.end(), last));
    }
}
