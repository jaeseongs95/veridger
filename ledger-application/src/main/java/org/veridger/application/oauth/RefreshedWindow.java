// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.oauth;

import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/** The choices of the "last refreshed" filter of the connections on {@code /oauth}: how far back a refresh counts. */
enum RefreshedWindow {
    DAY("24h", Duration.ofHours(24)),
    WEEK("7d", Duration.ofDays(7)),
    MONTH("30d", Duration.ofDays(30));

    private final String token;
    private final Duration length;

    RefreshedWindow(String token, Duration length) {
        this.token = token;
        this.length = length;
    }

    /**
     * The earliest refresh that the window a query parameter names lets through when it ends at {@code now}; null, which is no
     * limit, for no parameter, a blank one or one the select list does not offer.
     */
    static @Nullable Instant startBefore(@Nullable String raw, Instant now) {
        if (raw == null) {
            return null;
        }
        String trimmed = raw.strip();
        for (RefreshedWindow window : values()) {
            if (Objects.equals(window.token, trimmed)) {
                return now.minus(window.length);
            }
        }
        return null;
    }
}
