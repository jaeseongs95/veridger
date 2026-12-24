// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.release;

import java.util.regex.Pattern;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.jspecify.annotations.Nullable;

/**
 * The one form of the repository that releases come from, {@code owner/name}. The value becomes two segments of the path of a
 * download URL, so a name of dots ({@code .}, {@code ..}) or two dots in a row would name another path of the host. The
 * installer, the host updater, the admin console and the scripts in {@code deploy/} accept the same values.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class RepositorySlug {

    private static final String SEGMENT = "(?!\\.(?:/|$))[A-Za-z0-9_.-]{1,100}";
    private static final Pattern FORM = Pattern.compile("(?!.*\\.\\.)" + SEGMENT + "/" + SEGMENT);

    /** Whether {@code value} is {@code owner/name} of plain characters, with no segment that is {@code .} and no {@code ..}. */
    public static boolean isValid(@Nullable String value) {
        return value != null && FORM.matcher(value).matches();
    }

    /**
     * The value when it is a repository.
     *
     * @throws IllegalArgumentException when it is not; the message does not repeat the value
     */
    public static String require(String value) {
        if (!isValid(value)) {
            throw new IllegalArgumentException("the repository must have the form owner/name");
        }
        return value;
    }
}
