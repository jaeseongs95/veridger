// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.value;

import java.util.Locale;
import java.util.Objects;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;

/**
 * Length and normalisation rule of a text field. Lengths count characters (code points), not bytes. An optional
 * field that is blank becomes {@code null}; a required field that is blank is rejected. A column never holds
 * an empty string. Fields marked trimmed are stored stripped.
 *
 * <p>The characters follow the one policy of human-entered text, {@link VisibleText}: a value without a visible glyph (white space,
 * Hangul fillers, combining marks only) is blank, and a control, format (bidirectional), surrogate, unassigned or private-use
 * character is refused with {@link ValidationReason#CONTAINS_CONTROL_CHAR}. A field of one line also refuses line breaks and tabs;
 * a field of many lines keeps LF and TAB and stores CR LF and CR as LF.
 */
public enum TextRule {
    TITLE(300, false, Lines.ONE),
    SYMPTOM(4000, false, Lines.MANY),
    ROOT_CAUSE(4000, false, Lines.MANY),
    SUMMARY(4000, false, Lines.MANY),
    ACCEPTANCE_CRITERIA(4000, false, Lines.MANY),
    PRIORITY(32, true, Lines.ONE),
    PURPOSE(4000, false, Lines.MANY),
    SUCCESS_CONDITION(4000, false, Lines.MANY),
    /**
     * 20000: {@code origin_ref} is a long text column. The write limit leaves room for a long imported value so that it can be
     * saved again; the request size of the server bounds the rest.
     */
    ORIGIN_REF(20000, false, Lines.MANY),
    ORIGIN_QUOTE(2000, false, Lines.MANY),
    MILESTONE_NAME(100, true, Lines.ONE),
    MILESTONE_DESCRIPTION(1000, true, Lines.MANY),
    GOAL_LABEL(200, false, Lines.ONE),
    /** 200: room for the long codes of imported milestone criteria. */
    CRITERION_CODE(200, false, Lines.ONE),
    CRITERION_TEXT(4000, false, Lines.MANY),
    OBSERVATION(4000, true, Lines.MANY),
    EVIDENCE(2000, true, Lines.MANY),
    SOURCE_QUOTE(2000, false, Lines.MANY),
    GRANT_NOTE(500, false, Lines.MANY),
    SESSION_ALIAS(80, true, Lines.ONE),
    DELIVERABLE_REF(300, true, Lines.ONE),
    LOCATION(300, true, Lines.ONE),
    DELIVERABLE_SUMMARY(1000, true, Lines.MANY),
    /** 2000: room for external check references (review report links, pipeline URLs, approval sheets). */
    CHECK_REF(2000, true, Lines.ONE),
    EVIDENCE_URI(2000, true, Lines.ONE),
    PROJECT_TITLE(200, true, Lines.ONE),
    PROJECT_NAME(200, true, Lines.ONE),
    CODE_NAME(200, true, Lines.ONE),
    CODE_DESCRIPTION(500, false, Lines.MANY),
    /** 200: one attribute of a common code ({@code atrb01} .. {@code atrb10}), a value that describes the code itself. */
    CODE_ATTRIBUTE(200, true, Lines.ONE),
    /** 200: the names of a project attribute definition and its default value. */
    ATTRIBUTE_NAME(200, true, Lines.ONE),
    /** 1000: a free text value of a project attribute. */
    ATTRIBUTE_TEXT(1000, true, Lines.MANY),
    /** 8000: the four parts of the text of an architecture decision record. */
    CONTEXT(8000, false, Lines.MANY),
    DECISION(8000, false, Lines.MANY),
    ALTERNATIVES(8000, false, Lines.MANY),
    CONSEQUENCES(8000, false, Lines.MANY),
    METHOD_SUMMARY(10000, false, Lines.MANY),
    ENVIRONMENT(2000, true, Lines.MANY),
    VERIFICATION_WAIVED_REASON(2000, true, Lines.MANY),
    TESTS_WAIVED_REASON(2000, true, Lines.MANY),
    RULES_WAIVED_REASON(1000, true, Lines.MANY),
    CHECK_WHAT(2000, true, Lines.MANY),
    CHECK_DETAIL(4000, false, Lines.MANY);

    /** Whether a field holds one line or many. */
    public enum Lines {
        ONE, MANY
    }

    private final int max;
    private final boolean trimmed;
    private final Lines lines;

    TextRule(int max, boolean trimmed, Lines lines) {
        this.max = max;
        this.trimmed = trimmed;
        this.lines = lines;
    }

    public Lines lines() {
        return lines;
    }

    public String path() {
        return name().toLowerCase(Locale.ROOT);
    }

    public int max() {
        return max;
    }

    /** The value, or a validation failure when it is blank or too long. */
    public String required(String raw) {
        return required(path(), raw);
    }

    /** As {@link #required(String)} reporting {@code fieldPath} on validation failure. */
    public String required(String fieldPath, String raw) {
        String value = optional(fieldPath, raw);
        if (value == null) {
            throw ValidationException.invalid(fieldPath, ValidationReason.REQUIRED);
        }
        return value;
    }

    /**
     * The value of a field that has to be given and may be empty (purpose, success condition, symptom, root cause,
     * summary, acceptance criteria, criterion text): {@code null} fails with REQUIRED; blank becomes {@code ""},
     * which the row stores as NULL via {@link #emptyToNull}.
     */
    public String givenOrEmpty(String raw) {
        if (raw == null) {
            throw ValidationException.invalid(path(), ValidationReason.REQUIRED);
        }
        String value = optional(raw);
        return value == null ? "" : value;
    }

    /** Stores NULL for an empty string (portability across DBMSes that distinguish '' vs NULL). */
    public static String emptyToNull(String text) {
        return text == null || text.isEmpty() ? null : text;
    }

    /**
     * Whether a stored value is exactly what {@link #required} would store for it: not blank, stripped when the rule trims, and at
     * most {@link #max()} characters. A value that fails this cannot be found again by a lookup that normalises its input with
     * this rule.
     */
    public boolean isNormalized(String value) {
        return value != null && Objects.equals(normalized(value), value) && VisibleText.firstDisallowed(value, multiLine()) < 0
                && value.codePointCount(0, value.length()) <= max;
    }

    /** The value, or {@code null} when it is absent or blank; too long fails validation. */
    public String optional(String raw) {
        return optional(path(), raw);
    }

    /** As {@link #optional(String)} reporting {@code fieldPath} when too long. */
    public String optional(String fieldPath, String raw) {
        String value = normalized(raw);
        if (value == null) {
            return null;
        }
        int bad = VisibleText.firstDisallowed(value, multiLine());
        if (bad >= 0) {
            throw ValidationException.invalid(fieldPath, ValidationReason.CONTAINS_CONTROL_CHAR, VisibleText.codePointName(bad));
        }
        if (value.codePointCount(0, value.length()) > max) {
            throw ValidationException.invalid(fieldPath, ValidationReason.MUST_BE_AT_MOST_CHARS, String.valueOf(max));
        }
        return value;
    }

    /**
     * The value as {@link #optional} stores it, without the checks of its characters and length: {@code null} when it is absent or
     * has no visible glyph ({@link VisibleText#hasVisibleGlyph}), else with CR LF and CR as LF in a field of many lines, and
     * stripped of invisible edge characters ({@link VisibleText#stripEdges}: white space such as U+3000, Hangul fillers) when the
     * field is trimmed.
     * For a caller that only looks a stored value up by it; a value that is too long matches no stored value.
     */
    public String normalized(String raw) {
        if (raw == null || !VisibleText.hasVisibleGlyph(raw)) {
            return null;
        }
        String value = multiLine() ? raw.replace("\r\n", "\n").replace('\r', '\n') : raw;
        return trimmed ? VisibleText.stripEdges(value) : value;
    }

    private boolean multiLine() {
        return lines == Lines.MANY;
    }
}
