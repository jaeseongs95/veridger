// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.regex.Matcher;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.admin.support.AdminTest;
import org.veridger.admin.support.Browser;
import org.veridger.admin.support.Seeds;
import org.veridger.admin.support.Seeds.Seeded;
import org.veridger.application.ci.CiTokenService;
import org.veridger.application.ci.OidcTrustService;
import org.veridger.application.workrule.WorkRuleSetService;
import org.veridger.domain.value.TextRule;
import org.veridger.domain.workrule.WorkRuleText;
import org.veridger.testing.TestOwners;

/** An input of a page takes as many characters as the server takes for the same field. */
@VeridgerKind("INT")
@AdminTest
@RequiredArgsConstructor
class InputLimitsTest {

    private final MockMvc mvc;
    private final Seeds seeds;
    private final WorkRuleSetService sets;

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-NEW-k2-1")
    @Test
    @DisplayName("the label, claim name, rule set name, source quote and milestone name inputs take what the server takes")
    void theInputsHaveTheLimitsOfTheServer() throws Exception {
        Seeded project = seeds.project();
        String set = "L" + project.code();
        sets.addSharedSet(set, "A set", TestOwners.OWNER);
        Browser browser = Browser.signedIn(mvc);

        String ci = page(browser, "/projects/" + project.project() + "/ci");
        assertLimit(ci, "ci-token-label", CiTokenService.MAX_LABEL_LENGTH);
        assertLimit(ci, "ci-oidc-label", OidcTrustService.MAX_LABEL_LENGTH);
        assertLimit(ci, "ci-oidc-ref-claim", OidcTrustService.MAX_CLAIM_NAME_LENGTH);
        assertLimit(ci, "ci-oidc-commit-claim", OidcTrustService.MAX_CLAIM_NAME_LENGTH);
        assertLimit(page(browser, "/rule-sets"), "set-name", WorkRuleText.MAX_SET_NAME);
        String detail = page(browser, "/rule-sets/" + set);
        assertLimit(detail, "rename-set-name", WorkRuleText.MAX_SET_NAME);
        assertLimit(detail, "new-rule-quote", WorkRuleText.MAX_SOURCE_QUOTE);
        assertLimit(page(browser, "/milestones?project=" + project.project()), "modal-milestone-add-name",
                TextRule.MILESTONE_NAME.max());
    }

    private static void assertLimit(String html, String id, int limit) {
        Matcher input = Pattern.compile("<input\\b[^>]*\\bid=\"" + id + "\"[^>]*>").matcher(html);
        assertThat(input.find()).as("the page has the input %s", id).isTrue();
        assertThat(input.group()).as(id).contains("maxlength=\"" + limit + "\"");
    }

    private String page(Browser browser, String uri) throws Exception {
        return browser.perform(browser.get(uri)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
    }
}
