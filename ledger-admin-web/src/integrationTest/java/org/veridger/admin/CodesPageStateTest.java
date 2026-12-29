// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.concurrent.atomic.AtomicInteger;
import lombok.RequiredArgsConstructor;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.admin.support.AdminTest;
import org.veridger.admin.support.Browser;
import org.veridger.admin.support.Page;
import org.veridger.application.admin.CommonCodeService;
import org.veridger.application.admin.CommonCodeService.CodeCommand;
import org.veridger.testing.TestOwners;
import org.springframework.test.web.servlet.MockMvc;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/**
 * (the admin side; the MCP side is {@code CodeRowWireTest}, the reactivation confirmation is ADM-005 in {@code FormsTest}):
 * the state of a code is the enum {@code CodeState}, and the codes page is given an active and a retired code with the states
 * {@code ACTIVE} and {@code INACTIVE}; their labels are tested with the components (frontend/test).
 */
@VeridgerKind("INT")
@AdminTest
@RequiredArgsConstructor
class CodesPageStateTest {

    private static final AtomicInteger SEQUENCE = new AtomicInteger();

    private final MockMvc mvc;

    private final CommonCodeService codes;

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7594")
    @Test
    @DisplayName("the codes page is given an active and a retired code with the states ACTIVE and INACTIVE")
    void theCodesPageShowsBothStates() throws Exception {
        int number = SEQUENCE.incrementAndGet();
        String live = "STATE_LIVE_" + number;
        String retired = "STATE_OLD_" + number;
        codes.set(new CodeCommand("ISSUE_CATEGORY", live, "살아 있는", "Live", null, null, 40, "ACTIVE"), TestOwners.OWNER);
        codes.set(new CodeCommand("ISSUE_CATEGORY", retired, "폐기한", "Retired", null, null, 41, "INACTIVE"),
                TestOwners.OWNER);

        Page page = Browser.signedIn(mvc).page("/codes");

        assertThat(page.entry("/codes", "/code", live).path("state").asString()).isEqualTo("ACTIVE");
        assertThat(page.entry("/codes", "/code", retired).path("state").asString()).isEqualTo("INACTIVE");
    }
}
