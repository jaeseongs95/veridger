// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.rule;

import java.util.Collection;

/**
 * The count of the cases of a scope by their standing. A scope is satisfied when it holds at least one case and every case is met
 * or waived; an empty scope is never satisfied.
 */
public record TestTally(int members, int met, int waived, int notRun, int failed, int errored, int skipped, int unstable) {

    public static final TestTally EMPTY = new TestTally(0, 0, 0, 0, 0, 0, 0, 0);

    /** The count of {@code standings}. */
    public static TestTally of(Collection<TestStanding> standings) {
        int[] n = new int[TestStanding.values().length];
        for (TestStanding standing : standings) {
            n[standing.ordinal()]++;
        }
        return new TestTally(standings.size(), n[TestStanding.MET.ordinal()], n[TestStanding.WAIVED.ordinal()],
                n[TestStanding.NOT_RUN.ordinal()], n[TestStanding.FAIL.ordinal()], n[TestStanding.ERROR.ordinal()],
                n[TestStanding.SKIP.ordinal()], n[TestStanding.UNSTABLE.ordinal()]);
    }

    /** The cases that are neither met nor waived. */
    public int unmet() {
        return notRun + failed + errored + skipped + unstable;
    }

    /** Whether the scope holds a case and every case is met or waived. */
    public boolean satisfied() {
        return members > 0 && unmet() == 0;
    }

    /** The counts of the unmet cases, as {@code not_run=N, fail=N, error=N, skip=N, unstable=N}. */
    public String unmetSummary() {
        return "not_run=" + notRun + ", fail=" + failed + ", error=" + errored + ", skip=" + skipped + ", unstable="
                + unstable;
    }
}
