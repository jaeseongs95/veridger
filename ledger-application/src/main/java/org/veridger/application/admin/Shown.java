// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

import java.util.Collection;
import java.util.List;
import java.util.Objects;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.ConflictException;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.value.Sha256;
import org.veridger.domain.value.VisibleText;

/**
 * The fingerprint of the values that a page showed, for values that have no version of their own. The page carries it in its form;
 * the save makes it again from the values that are stored now, under the lock that keeps them from changing, and refuses when the
 * two differ: another request changed a value that the owner had not seen. A form that is shown again after a refusal keeps the
 * fingerprint it was sent with, so that sending it once more is refused again until the page is opened anew.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class Shown {

    /**
     * The fingerprint of the values in this order. Each value is written with its length and a list with its size, so a value that
     * is absent differs from an empty text, and {@code ["ab", "c"]} from {@code ["a", "bc"]}.
     */
    public static String of(@Nullable Object... values) {
        StringBuilder text = new StringBuilder();
        for (Object value : values) {
            append(text, value);
        }
        return Sha256.ofText(text.toString()).hex();
    }

    /**
     * Refuses a save that was not decided on the values that are stored now.
     *
     * @param shown   the fingerprint that the form carried
     * @param current the fingerprint of the values now, read after the lock that keeps them from changing
     * @param entity  what the values belong to, for the text of the refusal
     * @param id      its id
     * @throws ValidationException REQUIRED when the form carried none
     * @throws ConflictException   CHANGED_SINCE_READ when they differ
     */
    public static void require(@Nullable String shown, String current, String entity, String id) {
        if (VisibleText.token(shown).isEmpty()) {
            throw ValidationException.invalid("shown", ValidationReason.REQUIRED);
        }
        if (!Objects.equals(shown, current)) {
            throw new ConflictException(ConflictCode.CHANGED_SINCE_READ, List.of(entity, id));
        }
    }

    private static void append(StringBuilder text, @Nullable Object value) {
        switch (value) {
            case null -> text.append('-');
            case Collection<?> items -> {
                text.append('[').append(items.size()).append(':');
                items.forEach(item -> append(text, item));
            }
            default -> {
                String written = value.toString();
                text.append(written.length()).append(':').append(written);
            }
        }
    }
}
