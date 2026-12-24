// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.rule;

import org.veridger.domain.value.Token;

/** Which test cases of a milestone a page of its cases shows, by the standing of the case. */
public enum MilestoneCaseView implements Token {
    /** Every case that is not met. */
    UNMET("unmet"),
    /** The cases that failed, broke, or pass only on retries too often. */
    FAILED("failed"),
    /** The cases without a result, or whose latest result was skipped. */
    NOT_RUN("not_run"),
    /** Every case. */
    ALL("all");

    private final String token;

    MilestoneCaseView(String token) {
        this.token = token;
    }

    /** Whether a case of {@code standing} is shown. */
    public boolean shows(TestStanding standing) {
        return switch (this) {
            case ALL -> true;
            case UNMET -> !standing.satisfied();
            case FAILED -> standing == TestStanding.FAIL || standing == TestStanding.ERROR || standing == TestStanding.UNSTABLE;
            case NOT_RUN -> standing == TestStanding.NOT_RUN || standing == TestStanding.SKIP;
        };
    }

    @Override
    public String token() {
        return token;
    }
}
