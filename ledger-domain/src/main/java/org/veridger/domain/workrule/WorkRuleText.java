// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.workrule;

import java.text.Normalizer;
import org.jspecify.annotations.Nullable;
import org.veridger.attestation.ProductVersion;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.value.AdrId;
import org.veridger.domain.value.Reason;
import org.veridger.domain.value.VisibleText;

/**
 * Normalization (CRLF/CR to LF, Unicode NFC) and character-count bounds of work rule fields and limits. The characters follow the
 * one policy of human-entered text ({@link VisibleText#text}): no field holds a control, format (bidirectional), unassigned or
 * private-use character, a value without a visible glyph is blank, and a title, a set name and an ADR reference are one line.
 */
public final class WorkRuleText {

    public static final int MAX_TITLE = 200;
    public static final int MAX_BODY = 4000;
    public static final int MAX_SOURCE_QUOTE = 4000;
    public static final int MAX_ADR_REF = 64;
    public static final int MAX_SET_NAME = 100;

    /** Maximum number of active rules in one published rule set. */
    public static final int MAX_ACTIVE_RULES_PER_SET = 200;

    /** Maximum canonical size in UTF-8 bytes of one effective project ruleset. */
    public static final int MAX_CANONICAL_BYTES = 65_536;

    /** Minimum client hook release required for work-rule acknowledgement and delegated rule tools (derived from build major version). */
    public static final String MIN_HOOK_VERSION = ProductVersion.current().major() + ".0.0";

    private WorkRuleText() {
    }

    /** Normalizes line endings (CRLF and CR to LF) and applies Unicode NFC. */
    public static @Nullable String normalize(@Nullable String raw) {
        if (raw == null) {
            return null;
        }
        String lf = raw.replace("\r\n", "\n").replace("\r", "\n");
        return Normalizer.normalize(lf, Normalizer.Form.NFC);
    }

    public static String requiredTitle(@Nullable String raw) {
        return required("title", VisibleText.text("title", raw, false, true, MAX_TITLE));
    }

    public static String requiredBody(@Nullable String raw) {
        return required("body", VisibleText.text("body", raw, true, false, MAX_BODY));
    }

    public static @Nullable String optionalSourceQuote(@Nullable String raw) {
        return VisibleText.text("source_quote", raw, true, false, MAX_SOURCE_QUOTE);
    }

    public static @Nullable String optionalAdrRef(@Nullable String raw) {
        String value = VisibleText.text("adr_ref", raw, false, true, MAX_ADR_REF);
        if (value == null) {
            return null;
        }
        if (AdrId.parse(value).isEmpty()) {
            throw ValidationException.invalid("adr_ref", ValidationReason.ADR_ID_FORMAT);
        }
        return value;
    }

    public static String requiredSetName(@Nullable String raw) {
        return required("name", VisibleText.text("name", raw, false, true, MAX_SET_NAME));
    }

    /** Validates a required reason given as {@code field}: the rule of {@link Reason#validated(String, String)}. */
    public static String requiredReason(String field, @Nullable String raw) {
        return Reason.validated(field, raw);
    }

    /** Validates an optional rules waiver reason (when it has a visible glyph, must be 10..1000 characters). */
    public static @Nullable String optionalWaivedReason(@Nullable String raw) {
        if (VisibleText.text("rules_waived_reason", raw, true, true) == null) {
            return null;
        }
        return requiredReason("rules_waived_reason", raw);
    }

    private static String required(String field, @Nullable String value) {
        if (value == null) {
            throw ValidationException.invalid(field, ValidationReason.REQUIRED);
        }
        return value;
    }
}
