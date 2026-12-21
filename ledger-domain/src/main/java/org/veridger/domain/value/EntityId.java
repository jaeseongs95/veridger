// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.value;

import java.util.Locale;
import java.util.Objects;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;

/**
 * An id of a task, specification or milestone criterion: 1 to {@value #MAX_LENGTH} characters with no whitespace (any Unicode
 * separator) and no control or format character, in any case. Ids are kept as given, so this is all the rule
 * there is; the id of an issue has its own format ({@link IssueId}). This record is the plain form; {@link TaskId},
 * {@link SpecId} and {@link CriterionId} add their own rules on top of {@link #PATTERN}.
 *
 * <p>Case does not depend on the DBMS collation: ids are compared exactly in Java ({@code equals}), an id that equals an
 * existing one when the case is ignored is refused when it is created, and the database keeps the upper-case {@link #key}
 * of every id under a UNIQUE constraint (so two creates that differ only in case collide on every DBMS).
 */
public record EntityId(String value) {

    /** The longest id, in characters (code points). */
    public static final int MAX_LENGTH = 120;

    /** No separator (spaces, no-break space, line and paragraph separators) and no control or format character. */
    public static final Pattern PATTERN = Pattern.compile("[^\\p{Z}\\p{C}]{1," + MAX_LENGTH + "}");

    /**
     * The key that makes the id unique whatever the collation of the database is: the id in upper case ({@link Locale#ROOT},
     * so the language of the machine does not matter). A case mapping can lengthen a text (the German sharp s is two letters), at
     * most three times, so the column of the key is three times as long as the id.
     */
    public static final int MAX_KEY_LENGTH = 3 * MAX_LENGTH;

    public EntityId(@Nullable String value) {
        requireValid("id", value);
        this.value = Objects.requireNonNull(value);
    }

    public static EntityId of(@Nullable String value) {
        return new EntityId(value);
    }

    /** The upper-case key of an id (the id is not checked here). */
    public static String key(String id) {
        return id.toUpperCase(Locale.ROOT);
    }

    static boolean isValid(@Nullable String value) {
        return value != null && PATTERN.matcher(value).matches();
    }

    static ValidationException malformed(String path) {
        return ValidationException.invalid(path, ValidationReason.MUST_BE_ID, Integer.toString(MAX_LENGTH));
    }

    static void requireValid(String path, @Nullable String value) {
        if (!isValid(value)) {
            throw malformed(path);
        }
    }
}
