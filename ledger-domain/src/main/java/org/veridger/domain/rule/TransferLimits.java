// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.rule;

import lombok.AccessLevel;
import lombok.NoArgsConstructor;

/** The rule of the file transfer that the client and the server both follow. */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class TransferLimits {

    /** The most bytes of a file that one request carries, the same for every client and every installation. */
    public static final int CHUNK_BYTES = 262_144;
}
