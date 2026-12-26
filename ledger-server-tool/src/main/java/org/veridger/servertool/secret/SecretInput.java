// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.secret;

import org.jspecify.annotations.Nullable;

/** Boundary to the hidden terminal input; the product implementation is {@link ConsoleSecretInput} only. */
public interface SecretInput {

    /**
     * Reads one secret without echo. The caller owns the returned array and wipes it.
     *
     * @return the typed characters, or null at end of input
     */
    char @Nullable [] read(String prompt);
}
