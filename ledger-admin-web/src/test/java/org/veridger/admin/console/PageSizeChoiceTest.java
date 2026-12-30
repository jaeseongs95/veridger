// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/** The rows of a page: the small sizes that fit a window, and the size of the page of a milestone. */
@VeridgerKind("UNIT")
class PageSizeChoiceTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8658")
    @Test
    @DisplayName("a list offers sizes small enough to show without scrolling, and the page of a milestone keeps its size")
    void smallSizesAndTheSizeOfAMilestonePage() {
        assertThat(Paging.SIZES).containsExactly(10, 15, 25, 50, 100);
        assertThat(MilestonePages.address(new MilestoneWorkspaceController.Shown("p", "m", null, null, null, null, null,
                null, null, 10))).contains("limit=10");
    }
}
