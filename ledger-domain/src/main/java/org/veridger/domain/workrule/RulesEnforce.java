// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.workrule;

import java.util.Objects;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.value.Token;
import org.veridger.domain.value.VisibleText;

/** Closed enforcement mode set for the system project attribute {@code rules_enforce}. */
public enum RulesEnforce implements Token {
    NONE,
    ACK,
    CHECK;

    @Override
    public String token() {
        return name();
    }

    /** Whether author MCP writes require acknowledging the current published revision. */
    public boolean requiresAck() {
        return this == ACK || this == CHECK;
    }

    /** Whether issue/task completion also requires checking MUST BEFORE_COMPLETE rules in the standing VER. */
    public boolean requiresCheck() {
        return this == CHECK;
    }

    /** Finds a matching enforcement mode, or empty when unknown. */
    public static Optional<RulesEnforce> find(@Nullable String raw) {
        String trimmed = VisibleText.token(raw);
        for (RulesEnforce mode : values()) {
            if (Objects.equals(mode.name(), trimmed)) {
                return Optional.of(mode);
            }
        }
        return Optional.empty();
    }

    /**
     * Resolves a stored {@code rules_enforce} value strictly against the closed set. Absent or blank defaults to
     * {@link #NONE}; an unknown value and a control or format character fail closed with {@code VALIDATION_FAILED}, so the gate
     * never opens on a corrupt or unrecognized value.
     */
    public static RulesEnforce parseStored(@Nullable String raw) {
        if (raw == null || VisibleText.isBlank("rules_enforce", raw)) {
            return NONE;
        }
        return find(raw).orElseThrow(
                () -> ValidationException.invalid("rules_enforce", ValidationReason.UNKNOWN_VALUE, raw));
    }
}
