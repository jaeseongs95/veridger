// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.admin.support.AdminTest;
import org.veridger.admin.support.Browser;
import org.veridger.application.admin.CommonCodeService;
import org.veridger.application.admin.CommonCodeService.CodeCommand;
import org.veridger.testing.TestOwners;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MockMvc;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/**
 * (the admin side; the MCP side is {@code CodeRowWireTest}, the reactivation confirmation is ADM-005 in {@code FormsTest}):
 * the state of a code is the enum {@code CodeState}, and the codes page shows an active and a retired code with the same texts as
 * before, {@code ACTIVE} and {@code INACTIVE} in the state of the row and the labels of the badge.
 */
@VeridgerKind("INT")
@AdminTest
class CodesPageStateTest {

    private static final AtomicInteger SEQUENCE = new AtomicInteger();

    @Autowired
    private MockMvc mvc;

    @Autowired
    private CommonCodeService codes;

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7594")
    @Test
    @DisplayName("the codes page shows an active and a retired code with the states ACTIVE and INACTIVE and their labels")
    void theCodesPageShowsBothStates() throws Exception {
        int number = SEQUENCE.incrementAndGet();
        String live = "STATE_LIVE_" + number;
        String retired = "STATE_OLD_" + number;
        codes.set(new CodeCommand("ISSUE_CATEGORY", live, "살아 있는", "Live", null, null, 40, "ACTIVE"), TestOwners.OWNER);
        codes.set(new CodeCommand("ISSUE_CATEGORY", retired, "폐기한", "Retired", null, null, 41, "INACTIVE"),
                TestOwners.OWNER);
        Browser browser = Browser.signedIn(mvc);

        String page = browser.perform(browser.get("/codes")).andExpect(status().isOk()).andReturn().getResponse()
                .getContentAsString();

        String liveRow = rowOf(page, live);
        String retiredRow = rowOf(page, retired);
        assertThat(liveRow).contains("data-code-state=\"ACTIVE\"").contains(">Active<");
        assertThat(retiredRow).contains("data-code-state=\"INACTIVE\"").contains(">Inactive<");
    }

    /** The table row of the code: from the {@code <tr} that holds the code to the end of that row. */
    private static String rowOf(String page, String code) {
        int at = page.indexOf(">" + code + "<");
        assertThat(at).as("the page lists the code %s", code).isNotNegative();
        int start = page.lastIndexOf("<tr", at);
        int end = page.indexOf("</tr>", at);
        assertThat(start).isNotNegative();
        assertThat(end).isGreaterThan(start);
        return page.substring(start, end);
    }
}
