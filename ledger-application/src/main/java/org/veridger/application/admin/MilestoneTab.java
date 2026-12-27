// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

import java.util.Locale;
import java.util.Objects;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.veridger.domain.rule.MilestoneStatus;
import org.veridger.domain.value.Tokens;
import org.veridger.domain.value.VisibleText;

/**
 * The tabs of the milestone list: {@link #ALL} shows every milestone, the other tabs are the names of {@link MilestoneStatus}.
 * A value rule and no service, so a controller can name a tab without reaching a screen service.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class MilestoneTab {

    /** The tab of the milestone list that shows every milestone. */
    public static final String ALL = "ALL";

    /**
     * The tab a page goes back to after a write: the tab {@code raw} names, in any case, or the tab of
     * {@link MilestoneStatus#ACTIVE} when {@code raw} is missing or names no tab (the write is done; the page only has to show a
     * list).
     */
    public static String orActive(@Nullable String raw) {
        String upper = upper(raw);
        if (upper == null) {
            return MilestoneStatus.ACTIVE.name();
        }
        if (ALL.equals(upper)) {
            return ALL;
        }
        for (MilestoneStatus value : MilestoneStatus.values()) {
            if (Objects.equals(value.name(), upper)) {
                return value.name();
            }
        }
        return MilestoneStatus.ACTIVE.name();
    }

    /**
     * The tab a page is asked for: {@link MilestoneStatus#ACTIVE} when {@code raw} is missing, {@link #ALL}, or the status it names
     * in any case; any other value is refused as an unknown status.
     */
    static String parse(@Nullable String raw) {
        String upper = upper(raw);
        if (upper == null) {
            return MilestoneStatus.ACTIVE.name();
        }
        if (ALL.equals(upper)) {
            return ALL;
        }
        return Tokens.parseName("status", upper, MilestoneStatus.values()).name();
    }

    private static @Nullable String upper(@Nullable String raw) {
        String text = VisibleText.token(raw);
        return text.isEmpty() ? null : text.toUpperCase(Locale.ROOT);
    }
}
