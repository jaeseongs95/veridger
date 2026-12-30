// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import lombok.RequiredArgsConstructor;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.http.HttpHeaders;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.util.MultiValueMap;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.admin.support.AdminTestSettings;
import org.veridger.admin.support.AttachmentFolders;
import org.veridger.admin.support.Browser;
import org.veridger.admin.support.Browser.Form;
import org.veridger.admin.support.FullAdminTest;
import org.veridger.admin.support.Page;
import org.veridger.admin.support.Seeds;
import org.veridger.admin.support.Seeds.Seeded;
import org.veridger.application.admin.CommonCodeService;
import org.veridger.application.admin.CommonCodeService.CodeCommand;
import org.veridger.application.workrule.WorkRuleSetService;
import org.veridger.testing.TestOwners;

/** What a page is told when a form is refused: that it was, and what it keeps of the form. */
@VeridgerKind("INT")
@FullAdminTest
@RequiredArgsConstructor
class RefusedFormPlaceTest extends AttachmentFolders {

    private final MockMvc mvc;
    private final Seeds seeds;
    private final CommonCodeService codes;
    private final WorkRuleSetService sets;

    private Page refused(String page, String action, MultiValueMap<String, String> fields) throws Exception {
        Browser owner = Browser.signedIn(mvc);
        String csrf = owner.csrfOf(page);
        owner.perform(owner.form("/reauth/token", Form.of("token", AdminTestSettings.TOKEN, "returnTo", "/oauth"), csrf))
                .andExpect(status().is3xxRedirection());
        Page answer = Page.of(owner.perform(owner.form(action, fields, csrf).header(HttpHeaders.ACCEPT_LANGUAGE, "en")
                .header("X-Veridger-Page", page)).andExpect(status().is4xxClientError()));
        assertThat(answer.refusal()).isNotBlank();
        assertThat(answer.url()).isEqualTo(page);
        return answer;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10333")
    @ParameterizedTest
    @CsvSource({"/oauth?tab=settings, /oauth/settings, oauth", "/oauth?tab=settings, /oauth/token-policy, oauth",
        "/attachments, /attachments/upload-limit, attachments"})
    @DisplayName("a refused setting shows the page of its form again with the reason, under the address of the page")
    void aRefusedSettingSaysSoAtItsForm(String page, String action, String component) throws Exception {
        Page answer = refused(page, action, Form.of("shown", Form.UNNAMED, "returnTo", page, "opState", "ON",
                "accessTokenTtl", "2h", "refreshTokenTtl", "30d", "manifestLimit", "512"));

        assertThat(answer.component()).isEqualTo(component);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10334")
    @Test
    @DisplayName("a refused retirement of a code comes back with the code and the state that was sent")
    void aRefusedRetirementOpensItsConfirmation() throws Exception {
        String name = "PLACE_" + seeds.project().code();
        codes.set(new CodeCommand("ISSUE_CATEGORY", name, "이름", "Name", null, null, 60, "ACTIVE"), TestOwners.OWNER);

        Page answer = refused("/codes", "/codes/state", Form.of("version", "99", "group", "ISSUE_CATEGORY", "code", name,
                "nameKo", "이름", "sortOrder", "60", "state", "INACTIVE"));

        assertThat(answer.component()).isEqualTo("codes");
        assertThat(answer.text("/codeStateForm/code")).isEqualTo(name);
        assertThat(answer.text("/codeStateForm/state")).isEqualTo("INACTIVE");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10335")
    @Test
    @DisplayName("a refused form comes back with the set to link and its order, the reason, and the chosen milestones with the "
            + "versions that were sent")
    void aRefusedFormKeepsWhatWasChosen() throws Exception {
        Seeded project = seeds.project();
        String first = "A" + project.code();
        String second = "B" + project.code();
        sets.addSharedSet(first, "First", TestOwners.OWNER);
        sets.addSharedSet(second, "Second", TestOwners.OWNER);
        String rules = "/projects/" + project.project() + "/rules";

        Page link = refused(rules, rules + "/sets/link", Form.of("setCode", second, "sortOrder", "7", "operationKey", "k".repeat(129)));
        assertThat(link.text("/linkSetForm/setCode")).isEqualTo(second);
        assertThat(link.at("/linkSetForm/sortOrder").asInt()).isEqualTo(7);

        Page toggle = refused("/rule-sets/" + first, "/rule-sets/" + first + "/all-projects", Form.of("allProjects", "true",
                "version", "99", "reason", "A reason to keep", "reauthToken", AdminTestSettings.TOKEN));
        assertThat(toggle.text("/toggleReason")).isEqualTo("A reason to keep");
        assertThat(toggle.flag("/settingsRefused")).isTrue();

        seeds.milestone(project, "Spring");
        seeds.milestone(project, "Autumn");
        String same = seeds.milestoneId(project, "Spring");
        String changed = seeds.milestoneId(project, "Autumn");
        String list = "/milestones?project=" + project.project();
        String version = versionOf(list, same);
        MultiValueMap<String, String> chosen = Form.of("project", project.project(), "status", "CLOSED", "tab", "ACTIVE");
        chosen.add("milestoneIds", same);
        chosen.add("versions", version);
        chosen.add("milestoneIds", changed);
        chosen.add("versions", "99");
        assertThat(refused(list, "/milestones/status/bulk", chosen).texts("/chosenMilestones", ""))
                .containsExactlyInAnyOrder(same + ":" + version, changed + ":99");
    }

    /** The version that the row of the milestone carries. */
    private String versionOf(String list, String milestone) throws Exception {
        return Browser.signedIn(mvc).page(list).entry("/milestones", "/id", milestone).at("/version").asString();
    }
}
