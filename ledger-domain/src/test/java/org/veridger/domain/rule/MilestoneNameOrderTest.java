// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.rule;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/** AWM-08: milestone names in release order. */
@VeridgerKind("UNIT")
class MilestoneNameOrderTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2265")
    @Test
    @DisplayName("AWM-08: runs of digits compare by number (also beyond a long, and with leading zeros), other characters as they are, a shorter prefix first; names equal by number keep a total, stable order by their text")
    void awm08_namesCompareAsReleaseNumbers() {
        List<String> names = new ArrayList<>(List.of("v1.0.10", "1.0.10", "10.0.0", "1.0.9", "v1.0.9", "9.0.0", "1.0",
                "1.01", "1.1", "1.0.9-rc1", "1.0.9-rc10", "1.0.9-rc2", "99999999999999999999", "100000000000000000000", "a",
                "", "1.0.0"));
        names.sort(MilestoneNameOrder.ASCENDING);

        assertThat(names).containsExactly("", "1.0", "1.0.0", "1.0.9", "1.0.9-rc1", "1.0.9-rc2", "1.0.9-rc10", "1.0.10",
                "1.01", "1.1", "9.0.0", "10.0.0", "99999999999999999999", "100000000000000000000", "a", "v1.0.9",
                "v1.0.10");
        for (String left : names) {
            for (String right : names) {
                int forward = MilestoneNameOrder.ASCENDING.compare(left, right);
                assertThat(Integer.signum(forward)).as(left + " vs " + right)
                        .isEqualTo(-Integer.signum(MilestoneNameOrder.ASCENDING.compare(right, left)));
                assertThat(forward == 0).as(left + " equals " + right).isEqualTo(Objects.equals(left, right));
            }
        }
    }
}
