// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hookclient;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** The budget of a host call ({@link Deadline}). */
class DeadlineTest {

    @Test
    @DisplayName("RHS-08 a budget has what is left of it, at most the cap of a wait, and is passed when it is spent; no budget gives every wait its cap and never passes")
    void aBudgetCutsEveryWait() throws InterruptedException {
        Deadline long_ = Deadline.after(60_000);
        assertThat(long_.remainingMillis(5_000)).as("the cap of the wait is less than what is left").isEqualTo(5_000);
        assertThat(long_.remainingMillis(120_000)).as("what is left is less than the cap").isBetween(1L, 60_000L);
        assertThat(long_.passed()).isFalse();

        Deadline spent = Deadline.after(0);
        assertThat(spent.remainingMillis(5_000)).isLessThanOrEqualTo(0);
        assertThat(spent.passed()).isTrue();

        Deadline shortly = Deadline.after(30);
        Thread.sleep(60);
        assertThat(shortly.passed()).isTrue();
        assertThat(shortly.remainingMillis(5_000)).isNegative();

        Deadline none = Deadline.none();
        assertThat(none.remainingMillis(5_000)).isEqualTo(5_000);
        assertThat(none.remainingMillis(Long.MAX_VALUE)).isEqualTo(Long.MAX_VALUE);
        assertThat(none.passed()).isFalse();
    }
}
