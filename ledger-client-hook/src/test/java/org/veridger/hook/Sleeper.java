// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook;

import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.veridger.testing.Waits;
import java.time.Duration;

/** A process that does nothing for ten minutes: the stand-in for a program that a stale address file names and that never answers. */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class Sleeper {

    static void main() throws InterruptedException {
        Waits.hang(Duration.ofMinutes(10));
    }
}
