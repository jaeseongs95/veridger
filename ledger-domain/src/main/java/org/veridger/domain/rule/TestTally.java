// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.rule;

import java.util.Collection;
import java.util.Collections;

/**
 * The count of the cases of a scope by their standing. A scope is satisfied when it holds at least one case and every case is met;
 * an empty scope is never satisfied.
 */
public record TestTally(int members, int met, int notRun, int failed, int errored, int skipped, int unstable) {

    public static final TestTally EMPTY = new TestTally(0, 0, 0, 0, 0, 0, 0);

    /** The count of {@code standings}. */
    public static TestTally of(Collection<TestStanding> standings) {
        return new TestTally(standings.size(), Collections.frequency(standings, TestStanding.MET),
                Collections.frequency(standings, TestStanding.NOT_RUN), Collections.frequency(standings, TestStanding.FAIL),
                Collections.frequency(standings, TestStanding.ERROR), Collections.frequency(standings, TestStanding.SKIP),
                Collections.frequency(standings, TestStanding.UNSTABLE));
    }

    /** The cases that are not met. */
    public int unmet() {
        return notRun + failed + errored + skipped + unstable;
    }

    /** Whether the scope holds a case and every case is met. */
    public boolean satisfied() {
        return members > 0 && unmet() == 0;
    }

    /** The counts of the unmet cases, as {@code not_run=N, fail=N, error=N, skip=N, unstable=N}. */
    public String unmetSummary() {
        return "not_run=" + notRun + ", fail=" + failed + ", error=" + errored + ", skip=" + skipped + ", unstable="
                + unstable;
    }
}
