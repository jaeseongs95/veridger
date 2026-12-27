// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.workrule;

import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumSet;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.value.Token;
import org.veridger.domain.value.Tokens;
import org.veridger.domain.value.VisibleText;

/**
 * Work phases when a work rule applies. The declaration order is the canonical serialization order:
 * {@code GENERAL}, {@code BEFORE_COMPLETE}, {@code BEFORE_REVIEW}, {@code BEFORE_RELEASE}.
 */
public enum WorkRulePhase implements Token {
    GENERAL,
    BEFORE_COMPLETE,
    BEFORE_REVIEW,
    BEFORE_RELEASE;

    @Override
    public String token() {
        return name();
    }

    /** Returns the distinct phases sorted in canonical declaration order; rejects empty collections. */
    public static List<WorkRulePhase> canonicalRequired(@Nullable Collection<@Nullable WorkRulePhase> phases) {
        if (phases == null || phases.isEmpty()) {
            throw ValidationException.invalid("phases", ValidationReason.REQUIRED);
        }
        EnumSet<WorkRulePhase> ordered = EnumSet.noneOf(WorkRulePhase.class);
        for (WorkRulePhase phase : phases) {
            if (phase == null) {
                throw ValidationException.invalid("phases", ValidationReason.REQUIRED);
            }
            ordered.add(phase);
        }
        return List.copyOf(ordered);
    }

    /** Parses a list of phase tokens into distinct phases in canonical declaration order. */
    public static List<WorkRulePhase> parseRequired(@Nullable List<@Nullable String> raw) {
        if (raw == null || raw.isEmpty()) {
            throw ValidationException.invalid("phases", ValidationReason.REQUIRED);
        }
        EnumSet<WorkRulePhase> ordered = EnumSet.noneOf(WorkRulePhase.class);
        for (int i = 0; i < raw.size(); i++) {
            ordered.add(Tokens.parse("phases[" + i + "]", raw.get(i), values()));
        }
        return List.copyOf(ordered);
    }

    /** Encodes phases as a comma-separated canonical string for draft and proposal storage. */
    public static String encode(@Nullable Collection<@Nullable WorkRulePhase> phases) {
        List<WorkRulePhase> ordered = canonicalRequired(phases);
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < ordered.size(); i++) {
            if (i > 0) {
                out.append(',');
            }
            out.append(ordered.get(i).name());
        }
        return out.toString();
    }

    /**
     * Decodes a comma-separated stored phases string into canonical order. A piece without a visible glyph names no phase and is
     * passed over; a text of such pieces alone is refused.
     */
    public static List<WorkRulePhase> decode(@Nullable String encoded) {
        if (encoded == null || VisibleText.isBlank("phases", encoded)) {
            throw ValidationException.invalid("phases", ValidationReason.REQUIRED);
        }
        List<String> parts = new ArrayList<>();
        for (String piece : encoded.split(",")) {
            if (VisibleText.hasVisibleGlyph(piece)) {
                parts.add(VisibleText.token(piece));
            }
        }
        return parseRequired(parts);
    }
}
