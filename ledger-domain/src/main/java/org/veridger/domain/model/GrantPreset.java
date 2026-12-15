// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.model;

import java.text.Normalizer;
import java.time.Instant;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.OptionalInt;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.veridger.domain.rule.Scope;

/**
 * Reusable owner-defined session permission preset ({@code grant_preset} + {@code grant_preset_scope}).
 *
 * <p>Presets follow copy-on-apply semantics: selecting a preset pre-fills scope checkboxes (and optionally an expiry
 * horizon) in the admin console or OAuth consent screen without creating a live link to issued {@link SessionGrant}
 * rows. Editing or deleting a preset never alters existing grants.
 */
public record GrantPreset(
        String id,
        String name,
        String description,
        List<Scope> scopes,
        Integer defaultExpiryDays,
        long version,
        Instant createdAt,
        Instant updatedAt) {

    /** Maximum character length of a preset name. */
    public static final int NAME_MAX = 80;
    /** Maximum character length of the normalized lowercase lookup key ({@code grant_preset.name_key}). */
    public static final int NAME_KEY_MAX = 120;
    /** Maximum character length of an optional preset description. */
    public static final int DESCRIPTION_MAX = 240;
    /** Minimum optional default expiry horizon in days. */
    public static final int EXPIRY_DAYS_MIN = 1;
    /** Maximum optional default expiry horizon in days. */
    public static final int EXPIRY_DAYS_MAX = 3650;
    /** Maximum number of custom session permission presets per installation. */
    public static final int MAX_PRESETS = 50;

    private static final Pattern WHITESPACE_RUN = Pattern.compile("[\\s\\p{Z}]+", Pattern.UNICODE_CHARACTER_CLASS);
    private static final Pattern EDGE_WHITESPACE = Pattern.compile("(?:^[\\s\\p{Z}]+)|(?:[\\s\\p{Z}]+$)",
            Pattern.UNICODE_CHARACTER_CLASS);
    private static final Set<Scope> SENSITIVE_SCOPES = EnumSet.of(
            Scope.VERIFY, Scope.TEST_REVIEW, Scope.RULE_PUBLISH, Scope.RULE_PROPOSE);

    public GrantPreset {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(scopes, "scopes");
        Objects.requireNonNull(createdAt, "createdAt");
        Objects.requireNonNull(updatedAt, "updatedAt");
        // Canonicalize order to Scope.assignable() order and deduplicate
        Set<Scope> present = scopes.isEmpty() ? EnumSet.noneOf(Scope.class) : EnumSet.copyOf(scopes);
        scopes = Scope.assignable().stream().filter(present::contains).toList();
    }

    /**
     * Normalized lookup key for case-, Unicode-NFC-, and whitespace-insensitive name uniqueness.
     * Applies Unicode NFC normalization, collapses all Unicode whitespace (including fullwidth and non-breaking spaces)
     * to single ASCII spaces, trims edges, and lowercases with {@link Locale#ROOT}.
     */
    public static String normalizeNameKey(String rawName) {
        if (rawName == null) {
            return "";
        }
        String nfc = Normalizer.normalize(rawName, Normalizer.Form.NFC);
        String collapsed = WHITESPACE_RUN.matcher(nfc).replaceAll(" ").strip();
        return collapsed.toLowerCase(Locale.ROOT);
    }

    /** Trims leading and trailing Unicode whitespace (including non-breaking and fullwidth spaces). */
    public static String stripUnicodeWhitespace(String text) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        return EDGE_WHITESPACE.matcher(text).replaceAll("");
    }

    /**
     * Returns the first disallowed Unicode code point in {@code text}, rejecting control ({@code Cc}), format
     * ({@code Cf}, including zero-width and bidirectional controls), surrogate ({@code Cs}), private-use ({@code Co}),
     * unassigned ({@code Cn}), and line/paragraph separator ({@code Zl}, {@code Zp}) characters.
     */
    public static OptionalInt firstDisallowedCodePoint(String text) {
        if (text == null) {
            return OptionalInt.empty();
        }
        for (int i = 0; i < text.length(); ) {
            int cp = text.codePointAt(i);
            if (isDisallowedCodePoint(cp)) {
                return OptionalInt.of(cp);
            }
            i += Character.charCount(cp);
        }
        return OptionalInt.empty();
    }

    private static boolean isDisallowedCodePoint(int cp) {
        int type = Character.getType(cp);
        return type == Character.CONTROL || type == Character.FORMAT || type == Character.SURROGATE
                || type == Character.UNASSIGNED || type == Character.PRIVATE_USE
                || type == Character.LINE_SEPARATOR || type == Character.PARAGRAPH_SEPARATOR;
    }

    /** Assignable wire tokens in canonical display order. */
    public List<String> scopeTokens() {
        return scopes.stream().map(Scope::token).toList();
    }

    /** Comma-separated wire tokens for HTML {@code data-*} attributes. */
    public String scopeTokensCsv() {
        return scopes.stream().map(Scope::token).collect(Collectors.joining(","));
    }

    /** True when the preset contains any sensitive review or work-rule delegation scope. */
    public boolean hasSensitiveScopes() {
        return scopes.stream().anyMatch(SENSITIVE_SCOPES::contains);
    }

    public boolean hasVerify() {
        return scopes.contains(Scope.VERIFY);
    }

    public boolean hasTestReview() {
        return scopes.contains(Scope.TEST_REVIEW);
    }

    public boolean hasRulePublish() {
        return scopes.contains(Scope.RULE_PUBLISH);
    }

    public boolean hasRulePropose() {
        return scopes.contains(Scope.RULE_PROPOSE);
    }

    public int scopeCount() {
        return scopes.size();
    }
}
