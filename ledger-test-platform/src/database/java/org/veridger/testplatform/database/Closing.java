// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.testplatform.database;

import java.util.List;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;

/** The end of what holds several resources. */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
final class Closing {

    /** Runs every step in order, also after one that failed; the first failure is thrown with the later ones suppressed in it. */
    static void runAll(List<Runnable> steps) {
        RuntimeException first = null;
        for (Runnable step : steps) {
            try {
                step.run();
            } catch (RuntimeException failure) {
                if (first == null) {
                    first = failure;
                } else {
                    first.addSuppressed(failure);
                }
            }
        }
        if (first != null) {
            throw first;
        }
    }
}
