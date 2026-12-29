// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.value;

import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;

/**
 * The stable key of a test case: the identity that the test engine gives the test, normalized. The key is trimmed and put in
 * Unicode NFC, it holds at most {@value #MAX_BYTES} bytes of UTF-8, and it holds no control character, no bidirectional control
 * character and no id of the ledger (a key or a selector that names a ledger record would let an author bind a scope to a
 * record and narrow it around the rules). {@link #hash()} is the SHA-256 of the normalized key, unique within a project.
 */
public record TestCaseKey(String value) {

    /** The most bytes of UTF-8 of a normalized key. */
    public static final int MAX_BYTES = 512;

    /**
     * An id of the ledger anywhere in a text: an issue, defect, spec, task, decision record, verification or test id (both
     * pre-v17 and v17 kind-coded TC IDs). No id begins after a letter or a digit, nor after the underscore of a longer prefix
     * in capitals: the rest of a prefix of more than 32 characters is no project code.
     */
    private static final Pattern LEDGER_ID = Pattern.compile(
            "(?<![A-Za-z0-9])(?<![A-Z0-9]_)[A-Z][A-Z0-9_]{0,31}"
                    + "-(?:I|D|S|T|ADR|VER|TP|TR|TC(?:-[A-Z][A-Z0-9_]{0,31})?)-[0-9]{1,18}(?![0-9])");

    private static final String NOT_A_KEY = "not a normalized test case key";

    /** A key as {@link #of} gives it: the constructor refuses every text that {@link #of} would refuse or change. */
    public TestCaseKey(@Nullable String value) {
        try {
            if (value == null || !Objects.equals(value, checkedKey(value, "key"))) {
                throw new IllegalArgumentException(NOT_A_KEY);
            }
        } catch (ValidationException refused) {
            throw new IllegalArgumentException(NOT_A_KEY, refused);
        }
        this.value = value;
    }

    /**
     * The normalized key of {@code raw}, refused when it is empty, too long, holds a control character or names a ledger id.
     *
     * @param path the field the key came from, for the error
     */
    public static TestCaseKey of(@Nullable String raw, String path) {
        return new TestCaseKey(checkedKey(raw, path));
    }

    /** The one place of the rules of a key: {@link #check} and the length. */
    private static String checkedKey(@Nullable String raw, String path) {
        String text = check(raw, path);
        if (text.getBytes(StandardCharsets.UTF_8).length > MAX_BYTES) {
            throw ValidationException.invalid(path, ValidationReason.TEST_KEY_TOO_LONG, Integer.toString(MAX_BYTES));
        }
        return text;
    }

    /**
     * Checks a text that a selector or a key carries under the one policy of human-entered text ({@link VisibleText#text}): NFC,
     * no control or bidirectional character (refused before the edges are stripped), not blank, trimmed, and no ledger id;
     * returns the normalized text.
     */
    public static String check(@Nullable String raw, String path) {
        if (raw == null) {
            throw ValidationException.invalid(path, ValidationReason.REQUIRED);
        }
        String text = VisibleText.text(path, raw, false, true);
        if (text == null) {
            throw ValidationException.invalid(path, ValidationReason.MUST_NOT_BE_BLANK);
        }
        if (LEDGER_ID.matcher(text).find()) {
            throw ValidationException.invalid(path, ValidationReason.TEST_KEY_LEDGER_ID);
        }
        return text;
    }

    /** Whether {@code text} names an id of the ledger. */
    public static boolean namesLedgerId(@Nullable String text) {
        return text != null && LEDGER_ID.matcher(text).find();
    }

    /**
     * {@code text} with each ledger id in it replaced by {@code [id]}: a free text that a test file brings (a name, a message)
     * never carries a ledger id into the ledger or into a converted file.
     */
    public static @Nullable String withoutLedgerIds(@Nullable String text) {
        return text == null ? null : LEDGER_ID.matcher(text).replaceAll("[id]");
    }

    /** The SHA-256 of the key, in lower-case hex. */
    public String hash() {
        return Sha256.ofText(value).hex();
    }
}
