// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.value;

import java.time.Duration;

/** The text of a time span as the owner writes it: whole seconds in the largest exact unit ({@code d}, {@code h}, {@code m}, {@code s}). */
public final class DurationText {

    private DurationText() {
    }

    public static String format(Duration duration) {
        long seconds = duration.getSeconds();
        if (seconds > 0 && seconds % 86_400L == 0) {
            return (seconds / 86_400L) + "d";
        }
        if (seconds > 0 && seconds % 3600L == 0) {
            return (seconds / 3600L) + "h";
        }
        if (seconds > 0 && seconds % 60L == 0) {
            return (seconds / 60L) + "m";
        }
        return seconds + "s";
    }
}
