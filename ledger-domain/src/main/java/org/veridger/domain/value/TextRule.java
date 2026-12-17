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
 */
public enum TextRule {
    TITLE(300, false),
    SYMPTOM(4000, false),
    ROOT_CAUSE(4000, false),
    SUMMARY(4000, false),
    ACCEPTANCE_CRITERIA(4000, false),
    PRIORITY(32, true),
    PURPOSE(4000, false),
    SUCCESS_CONDITION(4000, false),
    /**
     * 20000: {@code origin_ref} is a long text column. The write limit leaves room for a long imported value so that it can be
     * saved again; the request size of the server bounds the rest.
     */
    ORIGIN_REF(20000, false),
    ORIGIN_QUOTE(2000, false),
    MILESTONE_NAME(100, true),
    MILESTONE_DESCRIPTION(1000, true),
    GOAL_LABEL(200, false),
    /** 200: room for the long codes of imported milestone criteria. */
    CRITERION_CODE(200, false),
    CRITERION_TEXT(4000, false),
    OBSERVATION(4000, true),
    EVIDENCE(2000, true),
    SOURCE_QUOTE(2000, false),
    GRANT_NOTE(500, false),
    SESSION_ALIAS(80, true),
    DELIVERABLE_REF(300, true),
    LOCATION(300, true),
    DELIVERABLE_SUMMARY(1000, true),
    /** 2000: room for external check references (review report links, pipeline URLs, approval sheets). */
    CHECK_REF(2000, true),
    EVIDENCE_URI(2000, true),
    PROJECT_TITLE(200, true),
    PROJECT_NAME(200, true),
    CODE_NAME(200, true),
    CODE_DESCRIPTION(500, false),
    /** 200: one attribute of a common code ({@code atrb01} .. {@code atrb10}), a value that describes the code itself. */
    CODE_ATTRIBUTE(200, true),
    /** 200: the names of a project attribute definition and its default value. */
    ATTRIBUTE_NAME(200, true),
    /** 1000: a free text value of a project attribute. */
    ATTRIBUTE_TEXT(1000, true),
    /** 8000: the four parts of the text of an architecture decision record. */
    CONTEXT(8000, false),
    DECISION(8000, false),
    ALTERNATIVES(8000, false),
    CONSEQUENCES(8000, false),
    METHOD_SUMMARY(10000, false),
    ENVIRONMENT(2000, true),
    VERIFICATION_WAIVED_REASON(2000, true),
    TESTS_WAIVED_REASON(2000, true),
    RULES_WAIVED_REASON(1000, true),
    CHECK_WHAT(2000, true),
    CHECK_DETAIL(4000, false);

    private final int max;
    private final boolean trimmed;

    TextRule(int max, boolean trimmed) {
        this.max = max;
        this.trimmed = trimmed;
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
        return raw.isBlank() ? "" : optional(raw);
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
        return value != null && !value.isBlank() && (!trimmed || Objects.equals(value.strip(), value))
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
        if (value.codePointCount(0, value.length()) > max) {
            throw ValidationException.invalid(fieldPath, ValidationReason.MUST_BE_AT_MOST_CHARS, String.valueOf(max));
        }
        return value;
    }

    /**
     * The value as {@link #optional} stores it, without the check of its length: {@code null} when it is absent or blank, else
     * stripped of white space ({@link String#strip}, so also of Unicode white space such as U+3000) when the field is trimmed.
     * For a caller that only looks a stored value up by it; a value that is too long matches no stored value.
     */
    public String normalized(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        return trimmed ? raw.strip() : raw;
    }
}
