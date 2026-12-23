// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.rule;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/** The standing of a test case from its latest results. */
@VeridgerKind("UNIT")
class TestStandingTest {

    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2202")
    @DisplayName("TCM-DOM-06 a case is met by a pass, waived, or unmet, and passing on retry too often makes it unstable")
    void standing() {
        assertThat(TestStanding.of(TestOutcome.PASS, false, 4, false)).isEqualTo(TestStanding.MET);
        assertThat(TestStanding.of(TestOutcome.PASS, true, 2, false)).isEqualTo(TestStanding.MET);
        assertThat(TestStanding.of(TestOutcome.PASS, true, 3, false)).isEqualTo(TestStanding.UNSTABLE);
        assertThat(TestStanding.of(TestOutcome.PASS, true, 3, true)).isEqualTo(TestStanding.WAIVED);
        assertThat(TestStanding.of(null, false, 0, false)).isEqualTo(TestStanding.NOT_RUN);
        assertThat(TestStanding.of(TestOutcome.FAIL, false, 0, false)).isEqualTo(TestStanding.FAIL);
        assertThat(TestStanding.of(TestOutcome.FAIL, false, 0, true)).isEqualTo(TestStanding.WAIVED);
        assertThat(TestStanding.of(TestOutcome.ERROR, false, 0, false)).isEqualTo(TestStanding.ERROR);
        assertThat(TestStanding.of(TestOutcome.SKIP, false, 0, false)).isEqualTo(TestStanding.SKIP);
        TestTally tally = TestTally.of(List.of(TestStanding.MET, TestStanding.WAIVED, TestStanding.FAIL,
                TestStanding.NOT_RUN, TestStanding.UNSTABLE));
        assertThat(tally.unmet()).isEqualTo(3);
        assertThat(tally.satisfied()).isFalse();
        assertThat(tally.unmetSummary()).isEqualTo("not_run=1, fail=1, error=0, skip=0, unstable=1");
        assertThat(TestTally.of(List.of(TestStanding.MET, TestStanding.WAIVED)).satisfied()).isTrue();
        assertThat(TestTally.EMPTY.satisfied()).isFalse();
    }
}
