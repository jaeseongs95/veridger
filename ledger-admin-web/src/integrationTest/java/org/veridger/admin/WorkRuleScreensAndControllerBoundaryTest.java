// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.flash;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.model;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.admin.support.AdminTest;
import org.veridger.admin.support.Browser;
import org.veridger.admin.support.Browser.Form;
import org.veridger.admin.support.Seeds;
import org.veridger.admin.support.Seeds.Seeded;
import org.veridger.application.workrule.WorkRuleModels.LinkedSetView;
import org.veridger.application.workrule.WorkRuleReadService;
import org.veridger.domain.workrule.WorkRuleSetState;

/**
 * End-to-end MockMvc boundary tests for {@code WorkRulesController} and {@code WorkRuleConsoleService}
 * covering project draft deletion, linked-set reordering, and shared-set detail/rename/draft-delete/revert/retire flows.
 */
@VeridgerKind("INT")
@AdminTest
@RequiredArgsConstructor
class WorkRuleScreensAndControllerBoundaryTest {

    private final MockMvc mvc;
    private final Seeds seeds;
    private final WorkRuleReadService workRulesRead;

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7934")
    @Test
    @DisplayName("Project draft delete and linked-set reorder endpoints persist state and redirect with expected flash keys")
    void projectDraftDeleteAndLinkedSetReorder() throws Exception {
        Seeded p = seeds.project();
        Browser owner = Browser.signedIn(mvc);
        String projectUrl = "/projects/" + p.project() + "/rules";
        String csrf = owner.csrfOf(projectUrl);

        // Save then delete a project draft
        owner.perform(owner.form(projectUrl + "/drafts", Form.of(
                "action", "ADD", "collect", "true", "operationKey", UUID.randomUUID().toString(),
                "expectedDraftRev", Long.toString(seeds.shownDraftRev(p.code())),
                "title", "Temporary Rule", "level", "SHOULD", "phases", "GENERAL",
                "role", "ALL", "kindCode", "PROCESS", "sortOrder", "10", "body", "Temporary body"), csrf))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl(projectUrl + "?tab=rules"));

        String draftId = workRulesRead.draftsOfSet(p.code()).getFirst().ruleId();
        csrf = owner.csrfOf(projectUrl);
        owner.perform(owner.form(projectUrl + "/drafts/delete", Form.of("ruleId", draftId,
                "expectedDraftRev", Long.toString(seeds.shownDraftRev(p.code()))), csrf))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl(projectUrl + "?tab=rules"))
                .andExpect(flash().attribute("flashKey", "rules.flash.draftDeleted"));
        assertThat(workRulesRead.draftsOfSet(p.code())).isEmpty();

        // Create two shared sets, link both to project, then reorder via /sets/reorder
        String setA = "WA" + p.code();
        String setB = "WB" + p.code();
        csrf = owner.csrfOf("/rule-sets");
        owner.perform(owner.form("/rule-sets", Form.of("code", setA, "name", "Web Set A"), csrf))
                .andExpect(status().is3xxRedirection());
        csrf = owner.csrfOf("/rule-sets");
        owner.perform(owner.form("/rule-sets", Form.of("code", setB, "name", "Web Set B"), csrf))
                .andExpect(status().is3xxRedirection());

        csrf = owner.csrfOf(projectUrl);
        owner.perform(owner.form(projectUrl + "/sets/link", Form.of("setCode", setA, "sortOrder", "10",
                "operationKey", UUID.randomUUID().toString()), csrf))
                .andExpect(status().is3xxRedirection());
        csrf = owner.csrfOf(projectUrl);
        owner.perform(owner.form(projectUrl + "/sets/link", Form.of("setCode", setB, "sortOrder", "20",
                "operationKey", UUID.randomUUID().toString()), csrf))
                .andExpect(status().is3xxRedirection());

        csrf = owner.csrfOf(projectUrl);
        owner.perform(owner.form(projectUrl + "/sets/reorder", Form.of("orderedCodes", setB + "," + setA,
                        "shown", Objects.requireNonNull(owner.page(projectUrl).text("/setOrderForm/shown"))), csrf))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl(projectUrl + "?tab=rules"))
                .andExpect(flash().attribute("flashKey", "rules.flash.setsReordered"));
        assertThat(workRulesRead.linkedSetsOfProject(p.project()))
                .extracting(LinkedSetView::setCode)
                .containsExactly(setB, setA);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7935")
    @Test
    @DisplayName("Shared-set detail, rename, draft-delete, publish, revert, and retire endpoints honor return paths and flash keys")
    void sharedSetDetailRenameDraftDeleteRevertAndRetire() throws Exception {
        Seeded p = seeds.project();
        Browser owner = Browser.signedIn(mvc);
        String code = "WS" + p.code();

        // Create shared set
        String csrf = owner.csrfOf("/rule-sets");
        owner.perform(owner.form("/rule-sets", Form.of("code", code, "name", "Shared Initial"), csrf))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/rule-sets"));

        // GET /rule-sets/{code}: the re-authentication leads back to the tab that the page shows, not to the text of the request
        owner.perform(owner.get("/rule-sets/" + code)).andExpect(status().isOk())
                .andExpect(model().attribute("reauthReturnTo", "/rule-sets/" + code + "?tab=rules"));
        Map<String, String> shownTabs = Map.of(" ", "rules", "publish", "publish", "Publish ", "publish",
                "publish&fromRev=1", "rules");
        for (Map.Entry<String, String> each : shownTabs.entrySet()) {
            owner.perform(owner.get("/rule-sets/{code}?tab={tab}", code, each.getKey())).andExpect(status().isOk())
                    .andExpect(model().attribute("reauthReturnTo", "/rule-sets/" + code + "?tab=" + each.getValue()));
        }

        // Rename shared set
        csrf = owner.csrfOf("/rule-sets/" + code);
        owner.perform(owner.form("/rule-sets/" + code + "/rename", Form.of("name", "Shared Renamed",
                        "shown", Objects.requireNonNull(owner.page("/rule-sets/" + code).text("/renameSetForm/shown"))), csrf))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/rule-sets/" + code))
                .andExpect(flash().attribute("flashKey", "rules.flash.setRenamed"));
        assertThat(workRulesRead.findSet(code).name()).isEqualTo("Shared Renamed");

        // Save then delete a shared draft
        csrf = owner.csrfOf("/rule-sets/" + code);
        owner.perform(owner.form("/rule-sets/" + code + "/drafts", Form.of(
                "action", "ADD", "collect", "true", "operationKey", UUID.randomUUID().toString(),
                "expectedDraftRev", Long.toString(seeds.shownDraftRev(code)),
                "title", "Shared Draft 1", "level", "MUST", "phases", "GENERAL",
                "role", "ALL", "kindCode", "PROCESS", "sortOrder", "10", "body", "Shared body 1"), csrf))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/rule-sets/" + code + "?tab=rules"));

        String draftId = workRulesRead.draftsOfSet(code).getFirst().ruleId();
        csrf = owner.csrfOf("/rule-sets/" + code);
        owner.perform(owner.form("/rule-sets/" + code + "/drafts/delete", Form.of("ruleId", draftId,
                "expectedDraftRev", Long.toString(seeds.shownDraftRev(code))), csrf))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/rule-sets/" + code + "?tab=rules"))
                .andExpect(flash().attribute("flashKey", "rules.flash.draftDeleted"));
        assertThat(workRulesRead.draftsOfSet(code)).isEmpty();

        // Save, publish rev 1, then revert to rev 1 via POST /rule-sets/{code}/revert
        csrf = owner.csrfOf("/rule-sets/" + code);
        owner.perform(owner.form("/rule-sets/" + code + "/drafts", Form.of(
                "action", "ADD", "collect", "true", "operationKey", UUID.randomUUID().toString(),
                "expectedDraftRev", Long.toString(seeds.shownDraftRev(code)),
                "title", "Published Shared Rule", "level", "MUST", "phases", "GENERAL",
                "role", "ALL", "kindCode", "PROCESS", "sortOrder", "10", "body", "Published body"), csrf))
                .andExpect(status().is3xxRedirection());
        csrf = owner.csrfOf("/rule-sets/" + code + "?tab=publish");
        owner.perform(owner.form("/rule-sets/" + code + "/publish", Form.of(
                "expectedDraftRev", Long.toString(seeds.shownDraftRev(code)),
                "reason", "Publish shared set revision 1"), csrf))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/rule-sets/" + code + "?tab=revisions"));

        csrf = owner.csrfOf("/rule-sets/" + code + "?tab=revisions");
        owner.perform(owner.form("/rule-sets/" + code + "/revert", Form.of("revNo", "1", "expectedDraftRev",
                Long.toString(workRulesRead.findSet(code).draftRev())), csrf))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/rule-sets/" + code + "?tab=publish"));
        assertThat(workRulesRead.draftsOfSet(code)).hasSize(1);

        // Retire unlinked shared set via POST /rule-sets/{code}/retire
        csrf = owner.csrfOf("/rule-sets/" + code);
        owner.perform(owner.form("/rule-sets/" + code + "/retire", Form.of(), csrf))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/rule-sets"))
                .andExpect(flash().attribute("flashKey", "rules.flash.setRetired"));
        assertThat(workRulesRead.findSet(code).state()).isEqualTo(WorkRuleSetState.RETIRED);
    }
}
