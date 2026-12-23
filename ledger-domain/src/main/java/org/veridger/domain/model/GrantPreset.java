// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.model;

import jakarta.validation.constraints.Positive;
import java.text.Normalizer;
import java.time.Instant;
import java.util.Collection;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.rule.Scope;
import org.veridger.domain.validation.Between;
import org.veridger.domain.value.VisibleText;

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
        @Nullable String description,
        List<Scope> scopes,
        @Between(min = GrantPreset.EXPIRY_DAYS_MIN, max = GrantPreset.EXPIRY_DAYS_MAX, path = "defaultExpiryDays")
        @Nullable Integer defaultExpiryDays,
        @Positive long version,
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

    private static final Set<Scope> SENSITIVE_SCOPES = EnumSet.of(
            Scope.VERIFY, Scope.TEST_REVIEW, Scope.RULE_PUBLISH, Scope.RULE_PROPOSE);

    public GrantPreset {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(scopes, "scopes");
        Objects.requireNonNull(createdAt, "createdAt");
        Objects.requireNonNull(updatedAt, "updatedAt");
        name = checkedName(name);
        description = checkedDescription(description);
        // Canonicalize order to Scope.assignable() order and deduplicate
        Set<Scope> present = present(scopes);
        scopes = Scope.assignable().stream().filter(present::contains).toList();
    }

    private static Set<Scope> present(Collection<? extends @Nullable Scope> given) {
        Set<Scope> present = EnumSet.noneOf(Scope.class);
        for (Scope scope : given) {
            if (scope == null) {
                throw ValidationException.invalid("scopes", ValidationReason.REQUIRED);
            }
            present.add(scope);
        }
        return present;
    }

    /** The name of a preset as it is stored, under the one policy of human-entered text ({@link VisibleText#text}). */
    public static String checkedName(@Nullable String raw) {
        String name = VisibleText.text("name", raw, false, true, NAME_MAX);
        if (name == null) {
            throw ValidationException.invalid("name", ValidationReason.REQUIRED);
        }
        return name;
    }

    /** The description of a preset as it is stored, {@code null} when it has none. */
    public static @Nullable String checkedDescription(@Nullable String raw) {
        return VisibleText.text("description", raw, false, true, DESCRIPTION_MAX);
    }

    /**
     * Normalized lookup key for name uniqueness, insensitive to case, white space and Unicode compatibility forms.
     * Applies Unicode NFKC normalization, so the forms of one letter (fullwidth and halfwidth letters and digits, ligatures) are
     * one name; collapses all Unicode whitespace (including fullwidth and non-breaking spaces) to single ASCII spaces, trims
     * edges, and lowercases with {@link Locale#ROOT}. Letters of different scripts that only look alike (the Latin and the Cyrillic
     * small a) stay different names: they are different letters, and a name may be written in any script. The name it is given
     * has passed the one policy of human-entered text ({@link VisibleText#text}), so it holds no control or format character.
     */
    public static String normalizeNameKey(@Nullable String rawName) {
        if (rawName == null) {
            return "";
        }
        // the fillers go first: NFKC turns a Hangul filler into a letter that takes part in a syllable
        String collapsed = VisibleText.collapseInvisibleRuns(
                Normalizer.normalize(VisibleText.collapseInvisibleRuns(rawName), Normalizer.Form.NFKC));
        if (!VisibleText.hasVisibleGlyph(collapsed)) {
            return "";
        }
        // lower case may leave a sequence that has a composed form
        return Normalizer.normalize(collapsed.toLowerCase(Locale.ROOT), Normalizer.Form.NFKC);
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
