// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.client.mcp;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.jspecify.annotations.Nullable;

/** Reads the parameters of a raw query or form body the way the stub servers and browsers of these tests need it. */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
final class QueryParameters {

    /**
     * The decoded {@code name=value} pairs of {@code query} in their order (a later pair of the same name wins); a pair
     * without a name or without {@code =} is left out, and no query gives no parameters.
     */
    static Map<String, String> parse(@Nullable String query) {
        Map<String, String> values = new LinkedHashMap<>();
        if (query == null) {
            return values;
        }
        for (String pair : query.split("&")) {
            int split = pair.indexOf('=');
            if (split > 0) {
                values.put(URLDecoder.decode(pair.substring(0, split), StandardCharsets.UTF_8),
                        URLDecoder.decode(pair.substring(split + 1), StandardCharsets.UTF_8));
            }
        }
        return values;
    }
}
