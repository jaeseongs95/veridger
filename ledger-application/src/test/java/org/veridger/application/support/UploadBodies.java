// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.support;

import lombok.AccessLevel;
import lombok.NoArgsConstructor;

/** The bodies of test uploads: deterministic bytes of a size and a seed, and the name a test file carries. */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class UploadBodies {

    public static final String NAME = "report.md";
    public static final String MEDIA_TYPE = "text/markdown";

    /** {@code size} bytes that depend only on {@code seed}. */
    public static byte[] body(int size, long seed) {
        byte[] bytes = new byte[size];
        long state = seed * 6364136223846793005L + 1442695040888963407L;
        for (int i = 0; i < size; i++) {
            state = state * 6364136223846793005L + 1L;
            bytes[i] = (byte) (state >>> 56);
        }
        return bytes;
    }
}
