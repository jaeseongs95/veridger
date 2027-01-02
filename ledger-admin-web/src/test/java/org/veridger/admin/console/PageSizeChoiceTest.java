// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.servlet.http.Cookie;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/** The rows of a page: the small sizes that fit a window, and the size of the page of a milestone. */
@VeridgerKind("UNIT")
class PageSizeChoiceTest {

    @AfterEach
    void forgetTheRequest() {
        RequestContextHolder.resetRequestAttributes();
    }

    private static void requestWithRows(@Nullable String rows) {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setCookies(new Cookie(Paging.ROWS_COOKIE, rows));
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8933")
    @Test
    @DisplayName("a list whose address gives no size takes the rows that the browser tells, and an address with a size wins")
    void rowsThatTheBrowserTells() {
        requestWithRows("10");

        assertThat(Paging.limitOf(null)).isEqualTo(10);
        assertThat(Paging.limitOf(50)).isEqualTo(50);
        assertThat(Paging.of("/tasks", Map.of(), null, null, null, "C1").nextHref()).contains("limit=10");
        requestWithRows("50");
        assertThat(TestPages.resultLimit(null)).isEqualTo(50);
        assertThat(TestPages.resultLimit(15)).isEqualTo(15);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8934")
    @Test
    @DisplayName("a number that only fitted a window is taken by a list of its own, and by a list of results up to its own ten")
    void rowsThatFittedAWindow() {
        requestWithRows("fit-25");
        assertThat(Paging.limitOf(null)).isEqualTo(25);
        assertThat(TestPages.resultLimit(null)).isEqualTo(10);
        requestWithRows("fit-15");
        assertThat(Paging.limitOf(null)).isEqualTo(15);
        assertThat(TestPages.resultLimit(null)).isEqualTo(10);
        assertThat(TestPages.resultLimit(50)).isEqualTo(50);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8935")
    @Test
    @DisplayName("a cookie that holds none of the offered sizes is ignored, and a request that is no list page reads none")
    void rowsThatAreNotTaken() {
        for (String rows : new String[] {"", "11", "1000", "-10", "010", "ten", "fit-", "fit-11", "fit-fit-10"}) {
            requestWithRows(rows);
            assertThat(Paging.limitOf(null)).as(rows).isEqualTo(25);
            assertThat(TestPages.resultLimit(null)).as(rows).isEqualTo(10);
        }
        requestWithRows("10");
        assertThat(Paging.apiLimitOf(null)).isEqualTo(25);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-NEWB11")
    @Test
    @DisplayName("a cookie of the rows without a value is ignored")
    void aCookieWithoutAValue() {
        requestWithRows(null);

        assertThat(Paging.limitOf(null)).isEqualTo(25);
        assertThat(TestPages.resultLimit(null)).isEqualTo(10);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8658")
    @Test
    @DisplayName("a list offers sizes small enough to show without scrolling, and the page of a milestone keeps its size")
    void smallSizesAndTheSizeOfAMilestonePage() {
        assertThat(Paging.SIZES).containsExactly(10, 15, 25, 50, 100);
        assertThat(MilestonePages.address(new MilestoneWorkspaceController.Shown("p", "m", null, null, null, null, null,
                null, null, 10))).contains("limit=10");
    }
}
