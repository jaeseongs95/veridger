// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.veridger.domain.model.LedgerSession;

/**
 * What a page of the console reads: the attributes of its template, and the generations of the sessions whose display names the
 * page labels the authors of its rows with. A page whose rows name no session has no sessions ({@code null}, not an empty list:
 * the label a template asks for on such a page is read for that one session author).
 *
 * @param attributes the model of the template, by name
 * @param sessions the sessions of the authors of the rows, or null when the page loaded none
 */
public record PageModel(Map<String, @Nullable Object> attributes, @Nullable List<LedgerSession> sessions) {

    /** A page that names no session author. */
    public static PageModel of(Map<String, @Nullable Object> attributes) {
        return new PageModel(attributes, null);
    }
}
