// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.value;

import org.jspecify.annotations.Nullable;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;

/**
 * The actor id of a row imported from another ledger that does not follow the author format; only an import and the
 * reads of imported rows produce it. It holds a visible glyph ({@link VisibleText#hasVisibleGlyph}); its other characters are
 * those of the row, so that an imported row can always be read.
 */
public record ImportedActorId(String value) implements ActorId {

    public ImportedActorId(@Nullable String value) {
        if (!VisibleText.hasVisibleGlyph(value) || value.codePointCount(0, value.length()) > 200) {
            throw ValidationException.invalid("actor_id", ValidationReason.IMPORTED_ACTOR_ID_LENGTH, "1", "200");
        }
        this.value = value;
    }
}
