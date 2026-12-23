// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.value;

import org.jspecify.annotations.Nullable;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;

/**
 * JSON text kept in a long text column (history changes, before_data, receipt response). The domain does not
 * parse it: the application builds it with its JSON mapper, the database stores it as it is.
 */
public record JsonDocument(String text) {

    public static final JsonDocument EMPTY_OBJECT = new JsonDocument("{}");

    public JsonDocument(@Nullable String text) {
        if (text == null || text.isBlank()) {
            throw ValidationException.invalid("json", ValidationReason.MUST_NOT_BE_BLANK);
        }
        this.text = text;
    }

    public static JsonDocument of(@Nullable String text) {
        return new JsonDocument(text);
    }
}
