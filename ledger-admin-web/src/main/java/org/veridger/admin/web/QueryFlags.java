// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.web;

import jakarta.servlet.http.HttpServletRequest;
import java.util.Objects;

/** Flags of the query of a request: a parameter that counts by being there, with or without a value. */
public final class QueryFlags {

    private QueryFlags() {
    }

    /** Whether the request carries the parameter {@code name}, as a parameter or as a bare word of its query. */
    public static boolean has(HttpServletRequest request, String name) {
        if (request.getParameterMap().containsKey(name)) {
            return true;
        }
        String qs = request.getQueryString();
        if (qs == null || qs.isEmpty()) {
            return false;
        }
        for (String part : qs.split("&")) {
            int eq = part.indexOf('=');
            if (Objects.equals(name, eq >= 0 ? part.substring(0, eq) : part)) {
                return true;
            }
        }
        return false;
    }
}
