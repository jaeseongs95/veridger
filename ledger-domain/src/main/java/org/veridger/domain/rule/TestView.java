// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.rule;

import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.veridger.domain.value.Token;

/**
 * What a read of the test cases of a project shows: the project catalog, one test case detail, the runs of a milestone,
 * one run with its results, the unmet gaps of a milestone, the scope of an issue/task, or the tags of the project.
 */
@RequiredArgsConstructor
public enum TestView implements Token {
    CATALOG("catalog"),
    CASE("case"),
    RUNS("runs"),
    RUN("run"),
    GAPS("gaps"),
    /** The selectors of the test scope of an issue or a task ({@code id}) and where the cases of the scope stand. */
    SCOPE("scope"),
    /** The tags that the test cases of the project can carry, those in use and the retired ones. */
    TAGS("tags");

    @Getter
    private final String token;
}
