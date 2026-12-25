// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook;

import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.veridger.hook.resident.HookService;

/** The beans of the shared context of the hook for the tests of the other packages, which cannot reach {@link HookContext}. */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class HookBeans {

    /** What answers the calls of the clients, with the commands of the shared context. */
    public static HookService service() {
        return HookContext.bean(HookService.class);
    }

    /** Runs the resident program in this thread until it ends, and returns its exit code. */
    public static int runProgram(String... words) {
        return Main.run(words);
    }
}
