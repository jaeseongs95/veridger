// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.workrule;

import java.text.Normalizer;
import java.util.List;
import java.util.Map;
import org.veridger.attestation.ProductVersion;
import org.veridger.domain.error.ValidationCode;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationIssue;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.value.AdrId;
import org.veridger.domain.value.Reason;
import org.veridger.domain.value.VisibleText;

/**
 * Normalization (CRLF/CR to LF, Unicode NFC) and character-count bounds of work rule fields and limits. The characters follow the
 * one policy of human-entered text ({@link VisibleText}): a value without a visible glyph is blank, a title, a set name and an ADR
 * reference are one line, and no field holds a control, format (bidirectional), unassigned or private-use character.
 */
public final class WorkRuleText {

    public static final int MAX_TITLE = 200;
    public static final int MAX_BODY = 4000;
    public static final int MAX_SOURCE_QUOTE = 4000;
    public static final int MAX_ADR_REF = 64;
    public static final int MAX_SET_NAME = 100;
    public static final int MIN_REASON = Reason.MIN;
    public static final int MAX_REASON = Reason.MAX;

    /** Maximum number of active rules in one published rule set. */
    public static final int MAX_ACTIVE_RULES_PER_SET = 200;

    /** Maximum canonical size in UTF-8 bytes of one effective project ruleset. */
    public static final int MAX_CANONICAL_BYTES = 65_536;

    /** Minimum client hook release required for work-rule acknowledgement and delegated rule tools (derived from build major version). */
    public static final String MIN_HOOK_VERSION = ProductVersion.current().major() + ".0.0";

    private WorkRuleText() {
    }

    /** Normalizes line endings (CRLF and CR to LF) and applies Unicode NFC. */
    public static String normalize(String raw) {
        if (raw == null) {
            return null;
        }
        String lf = raw.replace("\r\n", "\n").replace("\r", "\n");
        return Normalizer.normalize(lf, Normalizer.Form.NFC);
    }

    public static String requiredTitle(String raw) {
        String value = normalize(raw);
        if (!VisibleText.hasVisibleGlyph(value)) {
            throw ValidationException.invalid("title", ValidationReason.REQUIRED);
        }
        String trimmed = VisibleText.stripEdges(value);
        checkChars("title", trimmed, false);
        checkMax("title", trimmed, MAX_TITLE);
        return trimmed;
    }

    public static String requiredBody(String raw) {
        String value = normalize(raw);
        if (!VisibleText.hasVisibleGlyph(value)) {
            throw ValidationException.invalid("body", ValidationReason.REQUIRED);
        }
        checkChars("body", value, true);
        checkMax("body", value, MAX_BODY);
        return value;
    }

    public static String optionalSourceQuote(String raw) {
        String value = normalize(raw);
        if (!VisibleText.hasVisibleGlyph(value)) {
            return null;
        }
        checkChars("source_quote", value, true);
        checkMax("source_quote", value, MAX_SOURCE_QUOTE);
        return value;
    }

    public static String optionalAdrRef(String raw) {
        String value = normalize(raw);
        if (!VisibleText.hasVisibleGlyph(value)) {
            return null;
        }
        String trimmed = value.strip();
        checkMax("adr_ref", trimmed, MAX_ADR_REF);
        if (AdrId.parse(trimmed).isEmpty()) {
            throw ValidationException.invalid("adr_ref", ValidationReason.ADR_ID_FORMAT);
        }
        return trimmed;
    }

    public static String requiredSetName(String raw) {
        String value = normalize(raw);
        if (!VisibleText.hasVisibleGlyph(value)) {
            throw ValidationException.invalid("name", ValidationReason.REQUIRED);
        }
        String trimmed = VisibleText.stripEdges(value);
        checkChars("name", trimmed, false);
        checkMax("name", trimmed, MAX_SET_NAME);
        return trimmed;
    }

    /** Validates a required reason (10..1000 characters, trimmed, NFC/LF normalized). */
    public static String requiredReason(String field, String raw) {
        String value = normalize(raw);
        String trimmed = value == null ? "" : value.strip();
        int len = trimmed.codePointCount(0, trimmed.length());
        if (len < MIN_REASON || len > MAX_REASON) {
            if ("reason".equals(field)) {
                throw new ValidationException(ValidationCode.REASON_INVALID, List.of(),
                        List.of(new ValidationIssue(field, ValidationReason.MUST_BE_CHARS_RANGE,
                                List.of(Integer.toString(MIN_REASON), Integer.toString(MAX_REASON)))),
                        Map.of());
            }
            throw ValidationException.invalid(field, ValidationReason.MUST_BE_CHARS_RANGE,
                    Integer.toString(MIN_REASON), Integer.toString(MAX_REASON));
        }
        checkChars(field, trimmed, true);
        return trimmed;
    }

    /** Validates an optional rules waiver reason (when non-blank, must be 10..1000 characters). */
    public static String optionalWaivedReason(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        return requiredReason("rules_waived_reason", raw);
    }

    private static void checkChars(String field, String value, boolean multiLine) {
        int bad = VisibleText.firstDisallowed(value, multiLine);
        if (bad >= 0) {
            throw ValidationException.invalid(field, ValidationReason.CONTAINS_CONTROL_CHAR, VisibleText.codePointName(bad));
        }
    }

    private static void checkMax(String field, String value, int max) {
        if (value.codePointCount(0, value.length()) > max) {
            throw ValidationException.invalid(field, ValidationReason.MUST_BE_AT_MOST_CHARS, Integer.toString(max));
        }
    }
}
