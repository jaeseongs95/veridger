// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.rule;

import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.veridger.domain.value.Token;

/**
 * What a read of the test cases of a project shows: the project catalog, one test case detail, the runs of a milestone,
 * one run with its results, the unmet gaps of a milestone, the links of a record to the cases that check it, or the tags of the
 * project.
 */
@RequiredArgsConstructor
public enum TestView implements Token {
    CATALOG("catalog"),
    CASE("case"),
    RUNS("runs"),
    RUN("run"),
    GAPS("gaps"),
    /**
     * The links of a record ({@code id}) to the test cases that check it, its items, and for an issue or a task where the cases of
     * its test scope stand.
     */
    LINKS("links"),
    /** The tags that the test cases of the project can carry, those in use and the retired ones. */
    TAGS("tags"),
    /**
     * The purposes of the project; with a milestone, where each confirmed purpose stands there by its end-to-end test cases, the
     * ones not checked first.
     */
    PURPOSES("purposes"),
    /**
     * How far the records are checked by their test cases: with a milestone its issues, specifications and tasks, without one
     * the records of the project that belong to no milestone; one standing per record, by kind.
     */
    COVERAGE("coverage");

    @Getter
    private final String token;
}
