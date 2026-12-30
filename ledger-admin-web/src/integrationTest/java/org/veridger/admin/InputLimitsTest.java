// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;

import lombok.RequiredArgsConstructor;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.admin.support.AdminTest;
import org.veridger.admin.support.Browser;
import org.veridger.admin.support.Page;
import org.veridger.admin.support.Seeds;
import org.veridger.admin.support.Seeds.Seeded;
import org.veridger.application.ci.CiTokenService;
import org.veridger.application.ci.OidcTrustService;
import org.veridger.application.workrule.WorkRuleSetService;
import org.veridger.domain.value.TextRule;
import org.veridger.domain.workrule.WorkRuleText;
import org.veridger.testing.TestOwners;

/**
 * Each page is given the longest text that the server takes for its fields; that the inputs take no more is tested with the
 * components (frontend/test).
 */
@VeridgerKind("INT")
@AdminTest
@RequiredArgsConstructor
class InputLimitsTest {

    private final MockMvc mvc;
    private final Seeds seeds;
    private final WorkRuleSetService sets;

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10463")
    @Test
    @DisplayName("the pages are given the server's limits of the label, claim name, rule set name, source quote and milestone name")
    void theInputsHaveTheLimitsOfTheServer() throws Exception {
        Seeded project = seeds.project();
        String set = "L" + project.code();
        sets.addSharedSet(set, "A set", TestOwners.OWNER);
        Browser browser = Browser.signedIn(mvc);

        Page ci = browser.page("/projects/" + project.project() + "/ci");
        assertLimit(ci, "ciTokenLabel", CiTokenService.MAX_LABEL_LENGTH);
        assertLimit(ci, "oidcLabel", OidcTrustService.MAX_LABEL_LENGTH);
        assertLimit(ci, "oidcClaimName", OidcTrustService.MAX_CLAIM_NAME_LENGTH);
        assertLimit(browser.page("/rule-sets"), "ruleSetName", WorkRuleText.MAX_SET_NAME);
        Page detail = browser.page("/rule-sets/" + set);
        assertLimit(detail, "ruleSetName", WorkRuleText.MAX_SET_NAME);
        assertLimit(detail, "ruleSourceQuote", WorkRuleText.MAX_SOURCE_QUOTE);
        assertLimit(browser.page("/milestones?project=" + project.project()), "milestoneName", TextRule.MILESTONE_NAME.max());
    }

    private static void assertLimit(Page page, String name, int limit) {
        assertThat(page.at("/limits/" + name).asInt()).as(name).isEqualTo(limit);
    }
}
