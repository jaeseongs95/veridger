// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.rule;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

@VeridgerKind("UNIT")
class CoverageStandingTest {

    private static final String COMMIT = "a".repeat(40);

    /** Of ten thousand lines: a percentage in tenths shows how it is rounded. */
    private static final long LINES = 10_000;

    private static CodeCoverage coverage(long ran, long branches, long branchesRan) {
        return new CodeCoverage(COMMIT, new CodeCoverage.Part(LINES, ran), new CodeCoverage.Part(branches, branchesRan));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8314")
    @Test
    @DisplayName("a percentage is rounded down, and a minimum is held against the counted numbers: almost enough is not enough, no numbers are never enough, and no minimum judges nothing")
    void theCountedNumbersDecide() {
        CodeCoverage almost = coverage(7_999, 4, 3);

        assertThat(almost.lines().percent()).hasToString("79.9");
        assertThat(almost.branches().percent()).hasToString("75.0");
        assertThat(CoverageStanding.of(almost, 80, null)).isEqualTo(CoverageStanding.NOT_MET);
        assertThat(CoverageStanding.of(almost, 79, 75)).isEqualTo(CoverageStanding.MET);
        assertThat(CoverageStanding.of(almost, 79, 76)).isEqualTo(CoverageStanding.NOT_MET);
        assertThat(CoverageStanding.of(coverage(8_000, 0, 0), 80, 100)).as("code without a branch misses none")
                .isEqualTo(CoverageStanding.MET);
        assertThat(CoverageStanding.of(null, 1, null)).isEqualTo(CoverageStanding.NOT_REPORTED);
        assertThat(CoverageStanding.of(almost, null, null)).isEqualTo(CoverageStanding.NO_MINIMUM);
        assertThat(CoverageStanding.of(null, null, null)).isEqualTo(CoverageStanding.NO_MINIMUM);
    }
}
