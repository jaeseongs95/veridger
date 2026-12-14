// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.rule;

import org.veridger.domain.value.Token;

/**
 * Where one case of a scope stands for a completion: met by a first-attempt pass or a pass on retry (MET), let pass by an approved
 * waiver of the case (WAIVED), not run since the head revision of the plan (NOT_RUN), last failed (FAIL), last broke (ERROR),
 * last skipped (SKIP), or passing only on retries too often (UNSTABLE: at least {@value #UNSTABLE_LIMIT} of the latest
 * {@value #UNSTABLE_WINDOW} published results of the case passed only on a retry, and the latest one did).
 */
public enum TestStanding implements Token {
    MET,
    WAIVED,
    NOT_RUN,
    FAIL,
    ERROR,
    SKIP,
    UNSTABLE;

    /** How many of the latest published results of a case the rule of an unstable case reads. */
    public static final int UNSTABLE_WINDOW = 5;

    /** How many passes on retry among them make a case unstable. */
    public static final int UNSTABLE_LIMIT = 3;

    /**
     * The standing of a case.
     *
     * @param latest the latest counted outcome of the case since the head revision, or null when it was not run
     * @param latestFlaky whether that latest outcome is a pass on retry
     * @param flakyInWindow how many of the latest {@value #UNSTABLE_WINDOW} counted results of the case are passes on retry
     * @param waived whether an approved waiver of the case holds for the head revision
     */
    public static TestStanding of(TestOutcome latest, boolean latestFlaky, int flakyInWindow, boolean waived) {
        if (latest == TestOutcome.PASS && !(latestFlaky && flakyInWindow >= UNSTABLE_LIMIT)) {
            return MET;
        }
        if (waived) {
            return WAIVED;
        }
        if (latest == null) {
            return NOT_RUN;
        }
        return switch (latest) {
            case PASS -> UNSTABLE;
            case FAIL -> FAIL;
            case ERROR -> ERROR;
            case SKIP -> SKIP;
        };
    }

    /** Whether the case counts as satisfied. */
    public boolean satisfied() {
        return this == MET || this == WAIVED;
    }

    @Override
    public String token() {
        return name();
    }
}
