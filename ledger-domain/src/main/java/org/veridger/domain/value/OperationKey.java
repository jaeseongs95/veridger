// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.value;

import java.nio.charset.StandardCharsets;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;

/**
 * The idempotency key of a write call: the {@code operationKey} the caller sends with every write tool. The format is the one of
 * {@code artifact-begin}: 1 to 128 characters (code points), not blank. Blank and the characters it may not hold follow the one policy of
 * human-entered text ({@link VisibleText}); the key is kept as it is given, never trimmed, as it is compared with the one of a
 * retry. The server never makes a key up; a missing key is refused. A key that a caller gives comes through {@link #parse} or
 * {@link #find}; the constructor also takes the key of a stored row, which may be older than the rule on its characters.
 */
public record OperationKey(String value) {

    public static final int MIN_LENGTH = 1;
    public static final int MAX_LENGTH = 128;
    /** The name of the key in the arguments of a tool, and the path of a refusal. */
    public static final String WIRE_NAME = "operationKey";

    public OperationKey(@Nullable String value) {
        if (value == null) {
            throw ValidationException.invalid(WIRE_NAME, ValidationReason.REQUIRED);
        }
        if (!inRange(value)) {
            throw ValidationException.invalid(WIRE_NAME, ValidationReason.MUST_BE_CHARS_RANGE,
                    Integer.toString(MIN_LENGTH), Integer.toString(MAX_LENGTH));
        }
        this.value = value;
    }

    public static OperationKey parse(@Nullable String text) {
        int bad = text == null ? -1 : VisibleText.firstDisallowed(text, false);
        if (bad >= 0) {
            throw ValidationException.invalid(WIRE_NAME, ValidationReason.CONTAINS_CONTROL_CHAR, VisibleText.codePointName(bad));
        }
        return new OperationKey(text);
    }

    /** The key of the text, or none when the text is not a key; nothing is thrown. */
    public static Optional<OperationKey> find(@Nullable String text) {
        return text != null && inRange(text) && VisibleText.firstDisallowed(text, false) < 0
                ? Optional.of(new OperationKey(text)) : Optional.empty();
    }

    private static boolean inRange(String text) {
        return text.codePointCount(0, text.length()) <= MAX_LENGTH && VisibleText.hasVisibleGlyph(text);
    }

    /** The key of operation {@code index} of a batch: deterministic, different per index and per batch key. */
    public OperationKey derive(int index) {
        return new OperationKey(
                UUID.nameUUIDFromBytes((value + ":" + index).getBytes(StandardCharsets.UTF_8)).toString());
    }

    @Override
    public String toString() {
        return value;
    }
}
