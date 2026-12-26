// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.web;

import lombok.AccessLevel;
import lombok.NoArgsConstructor;

/**
 * The range of a request body limit, in bytes. A body without a declared length is read into one array of at most the limit plus
 * one byte (the one byte tells a body over the limit from one at it), and the length of a Java array is an {@code int}: the largest
 * limit is therefore {@code Integer.MAX_VALUE - 1}. The settings of both servers are validated against this range when they are
 * bound, and {@link BoundedBodyFilter} refuses to be made with a limit outside it, so no setting reaches a request.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class RequestBodyLimit {

    /** The smallest limit: one byte. */
    public static final long MIN_BYTES = 1L;

    /** The largest limit, {@value} bytes: the limit plus one byte must fit in one array. */
    public static final long MAX_BYTES = Integer.MAX_VALUE - 1L;

    /** Whether {@code bytes} is a limit that the filter can enforce. */
    public static boolean isUsable(long bytes) {
        return bytes >= MIN_BYTES && bytes <= MAX_BYTES;
    }

    static long require(long bytes) {
        if (!isUsable(bytes)) {
            throw new IllegalArgumentException("the request body limit must be between " + MIN_BYTES + "B and " + MAX_BYTES
                    + "B, not " + bytes + "B");
        }
        return bytes;
    }
}
