// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.gate;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import org.veridger.domain.model.HostKey;

/**
 * The live host key rows that the proofs of one transaction have read, by fingerprint. Every operation of a batch proves the
 * same token, so the batch reads its key once; everything else of the proof is checked for each operation.
 */
public final class HostKeyReads {

    private final Map<String, Optional<HostKey>> rows = new HashMap<>();

    Optional<HostKey> live(String fingerprint, Function<String, Optional<HostKey>> read) {
        return rows.computeIfAbsent(fingerprint, read);
    }
}
