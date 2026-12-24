// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.tests.ingest;

import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.veridger.domain.value.TestCaseKey;

/**
 * The message of a test result as the ledger keeps it: the one rule of an inline result, a line of a test NDJSON file and a case
 * of a JUnit XML file, so the same run gives the same rows whichever way it is sent. A message is the output of a test and not
 * something a person wrote for the ledger, so it is fitted and never refused.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class ResultMessage {

    /** The most characters (code points) that are kept of a message. */
    public static final int MAX_CHARS = 2000;
    /** The most characters (code points) that are kept of the message of one part of a result. */
    public static final int MAX_PART_CHARS = 500;

    private static final String MASK = "[id]";
    private static final int REPLACEMENT = 0xFFFD;

    /** The message of a result: {@link #of(String, int)} of at most {@link #MAX_CHARS} characters. */
    public static @Nullable String of(@Nullable String raw) {
        return of(raw, MAX_CHARS);
    }

    /**
     * {@code raw} with every ledger id masked, its edges stripped and at most {@code max} characters kept; a mask is kept
     * whole or not at all. A character that cannot be stored ({@link #unstorable}) becomes U+FFFD. Null when nothing is left.
     */
    public static @Nullable String of(@Nullable String raw, int max) {
        if (raw == null) {
            return null;
        }
        StringBuilder storable = new StringBuilder(raw.length());
        raw.codePoints().map(cp -> unstorable(cp) ? REPLACEMENT : cp).forEach(storable::appendCodePoint);
        String masked = TestCaseKey.withoutLedgerIds(storable.toString());
        if (masked == null || masked.isBlank()) {
            return null;
        }
        String text = masked.strip();
        if (text.codePointCount(0, text.length()) <= max) {
            return text;
        }
        int end = text.offsetByCodePoints(0, max);
        int mask = text.lastIndexOf(MASK, end - 1);
        if (mask >= 0 && end < mask + MASK.length()) {
            end = mask;
        }
        return text.substring(0, end).stripTrailing();
    }

    /** Whether the database cannot store {@code cp} in a text: a NUL, or half of a surrogate pair that stands alone. */
    private static boolean unstorable(int cp) {
        return cp == 0 || cp >= Character.MIN_SURROGATE && cp <= Character.MAX_SURROGATE;
    }
}
