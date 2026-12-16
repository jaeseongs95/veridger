// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.rule;

import org.veridger.domain.value.Token;

/**
 * What a read of the test cases of a project shows: the project catalog, one test case detail, the runs of a milestone,
 * one run with its results, the unmet gaps of a milestone, the scope of an issue/task, or the waivers of a milestone.
 */
public enum TestView implements Token {
    CATALOG("catalog"),
    CASE("case"),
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
