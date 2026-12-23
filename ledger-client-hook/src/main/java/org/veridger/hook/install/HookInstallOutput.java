// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook.install;

import java.util.function.Consumer;

/** Output sink injected into the hook installer so no class in this package accesses standard streams directly. */
public interface HookInstallOutput {

    /** Writes one informational line to standard output. */
    void stdout(String line);

    /** Writes one diagnostic or warning line to standard error. */
    void stderr(String line);

    /** Wraps stdout and stderr line consumers supplied by the process entry point. */
    static HookInstallOutput of(Consumer<String> stdout, Consumer<String> stderr) {
        return new HookInstallOutput() {
            @Override
            public void stdout(String line) {
                stdout.accept(line);
            }

            @Override
            public void stderr(String line) {
                stderr.accept(line);
            }
        };
    }
}
