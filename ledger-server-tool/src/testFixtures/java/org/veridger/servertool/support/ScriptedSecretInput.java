// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.support;

import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.veridger.servertool.secret.SecretInput;

/** Test double for the input boundary; the product implementation is Console.readPassword only. */
@RequiredArgsConstructor
public final class ScriptedSecretInput implements SecretInput {

    private final char @Nullable [] answer;
    @Getter
    private int reads;
    @Getter
    private @Nullable String lastPrompt;

    @Override
    public char @Nullable [] read(String prompt) {
        reads++;
        lastPrompt = prompt;
        return answer;
    }
}
