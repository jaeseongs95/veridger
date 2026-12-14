// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.rule;

import org.veridger.domain.value.Token;

/**
 * What a read of the test cases of a project shows: the catalog of its cases, a revision of the plan of a milestone (the head
 * when no id is given) with where the milestone stands, the differences of a revision, the runs of a milestone, one run with its
 * results, or the cases of the head that do not count yet.
 */
public enum TestView implements Token {
    CATALOG("catalog"),
    REVISION("revision"),
    DIFF("diff"),
    RUNS("runs"),
    RUN("run"),
    GAPS("gaps"),
    /** The selectors of the test scope of an issue or a task ({@code id}) and where the cases of the scope stand. */
    SCOPE("scope"),
    /** The waivers of cases of a milestone that are asked for or approved. */
    WAIVERS("waivers");

    private final String token;

    TestView(String token) {
        this.token = token;
    }

    @Override
    public String token() {
        return token;
    }
}
