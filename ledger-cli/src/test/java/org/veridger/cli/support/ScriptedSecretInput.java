// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.support;

import org.jspecify.annotations.Nullable;
import org.veridger.cli.secret.SecretInput;

/** Test double for the input boundary; the product implementation is Console.readPassword only. */
public final class ScriptedSecretInput implements SecretInput {

    private final char @Nullable [] answer;
    private int reads;
    private @Nullable String lastPrompt;

    public ScriptedSecretInput(char @Nullable [] answer) {
        this.answer = answer;
    }

    @Override
    public char @Nullable [] read(String prompt) {
        reads++;
        lastPrompt = prompt;
        return answer;
    }

    public int reads() {
        return reads;
    }

    public @Nullable String lastPrompt() {
        return lastPrompt;
    }
}
