// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * What a page of the console shows: the attributes of its model, by name. The display names of the session authors among them are
 * not part of it: the shell of the page reads them for the session IDs that the page holds.
 *
 * @param attributes the model of the page, by name
 */
public record PageModel(Map<String, @Nullable Object> attributes) {

    /** The page that shows {@code attributes}. */
    public static PageModel of(Map<String, @Nullable Object> attributes) {
        return new PageModel(attributes);
    }
}
