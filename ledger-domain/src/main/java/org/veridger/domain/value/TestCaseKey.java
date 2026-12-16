// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.value;

import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.Objects;
import java.util.regex.Pattern;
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

    /** An id of the ledger anywhere in a text: an issue, defect, spec, task, decision record, verification or test id (both pre-v17 and v17 kind-coded TC IDs). */
    private static final Pattern LEDGER_ID = Pattern.compile(
            "(?<![A-Za-z0-9_])[A-Z][A-Z0-9_]{0,31}-(?:I|D|S|T|ADR|VER|TP|TR|TC(?:-[A-Z][A-Z0-9_]{0,31})?)-[0-9]{1,18}(?![0-9])");

    public TestCaseKey {
        if (value == null || value.isEmpty() || !Objects.equals(value, normalized(value))) {
            throw new IllegalArgumentException("not a normalized test case key");
        }
    }

    /**
     * The normalized key of {@code raw}, refused when it is empty, too long, holds a control character or names a ledger id.
     *
     * @param path the field the key came from, for the error
     */
    public static TestCaseKey of(String raw, String path) {
        String text = check(raw, path);
        if (text.getBytes(StandardCharsets.UTF_8).length > MAX_BYTES) {
            throw ValidationException.invalid(path, ValidationReason.TEST_KEY_TOO_LONG, Integer.toString(MAX_BYTES));
        }
        return new TestCaseKey(text);
    }

    /**
     * Checks a text that a selector or a key carries: trimmed, NFC, not blank, no control or bidirectional character and no
     * ledger id; returns the normalized text.
     */
    public static String check(String raw, String path) {
        if (raw == null) {
            throw ValidationException.invalid(path, ValidationReason.REQUIRED);
        }
        String text = normalized(raw);
        if (text.isEmpty()) {
            throw ValidationException.invalid(path, ValidationReason.MUST_NOT_BE_BLANK);
        }
        for (int i = 0; i < text.length(); ) {
            int cp = text.codePointAt(i);
            if (controlling(cp)) {
                throw ValidationException.invalid(path, ValidationReason.TEST_KEY_CONTROL,
                        String.format("U+%04X", cp));
            }
            i += Character.charCount(cp);
        }
        if (LEDGER_ID.matcher(text).find()) {
            throw ValidationException.invalid(path, ValidationReason.TEST_KEY_LEDGER_ID);
        }
        return text;
    }

    /** Whether {@code text} names an id of the ledger. */
    public static boolean namesLedgerId(String text) {
        return text != null && LEDGER_ID.matcher(text).find();
    }

    /**
     * {@code text} with each ledger id in it replaced by {@code [id]}: a free text that a test file brings (a name, a message)
     * never carries a ledger id into the ledger or into a converted file.
     */
    public static String withoutLedgerIds(String text) {
        return text == null ? null : LEDGER_ID.matcher(text).replaceAll("[id]");
    }

    private static String normalized(String raw) {
        return Normalizer.normalize(raw.strip(), Normalizer.Form.NFC);
    }

    private static boolean controlling(int cp) {
        int type = Character.getType(cp);
        return type == Character.CONTROL || type == Character.FORMAT || type == Character.SURROGATE
                || type == Character.UNASSIGNED || type == Character.PRIVATE_USE
                || type == Character.LINE_SEPARATOR || type == Character.PARAGRAPH_SEPARATOR;
    }

    /** The SHA-256 of the key, in lower-case hex. */
    public String hash() {
        return Sha256.ofText(value).hex();
    }
}
