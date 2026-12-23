// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook;

/** The beans of the shared context of the hook for the tests of the other packages, which cannot reach {@link HookContext}. */
public final class HookBeans {

    private HookBeans() {}

    /** The command of the hook, with the codec, the hook and the key store of the shared context. */
    public static HookCli cli() {
        return HookContext.bean(HookCli.class);
    }
}
