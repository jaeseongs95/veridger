// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook;

import lombok.AccessLevel;
import lombok.NoArgsConstructor;

/** The beans of the shared context of the hook for the tests of the other packages, which cannot reach {@link HookContext}. */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class HookBeans {

    /** The command of the hook, with the codec, the hook and the key store of the shared context. */
    public static HookCli cli() {
        return HookContext.bean(HookCli.class);
    }

    /** Runs the resident program in this thread until it ends, and returns its exit code. */
    public static int runProgram(String... words) {
        return Main.run(words);
    }
}
