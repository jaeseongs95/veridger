// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.regex.Matcher;
import java.util.regex.Pattern;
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
import org.veridger.admin.support.Seeds;
import org.veridger.admin.support.Seeds.Seeded;
import org.veridger.application.admin.CommonCodeService;
import org.veridger.application.admin.CommonCodeService.CodeCommand;
import org.veridger.application.workrule.WorkRuleSetService;
import org.veridger.testing.TestOwners;

/** Where a page says that a form was refused, and what it keeps of the form. */
@VeridgerKind("INT")
@FullAdminTest
@RequiredArgsConstructor
class RefusedFormPlaceTest extends AttachmentFolders {

    private static final Pattern NEXT_FORM = Pattern.compile("data-refusal.*?<form[^>]* action=\"([^\"]*)\"", Pattern.DOTALL);

    private final MockMvc mvc;
    private final Seeds seeds;
    private final CommonCodeService codes;
    private final WorkRuleSetService sets;

    private String refused(String page, String action, MultiValueMap<String, String> fields) throws Exception {
        Browser owner = Browser.signedIn(mvc);
        String csrf = owner.csrfOf(page);
        owner.perform(owner.form("/reauth/token", Form.of("token", AdminTestSettings.TOKEN, "returnTo", "/oauth"), csrf))
                .andExpect(status().is3xxRedirection());
        String html = owner.perform(owner.form(action, fields, csrf).header(HttpHeaders.ACCEPT_LANGUAGE, "en"))
                .andExpect(status().is4xxClientError()).andReturn().getResponse().getContentAsString();
        assertThat(html).as("the page says it once").containsOnlyOnce("data-refusal");
        return html;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10333")
    @ParameterizedTest
    @CsvSource({"/oauth?tab=settings, /oauth/settings", "/oauth?tab=settings, /oauth/token-policy",
        "/attachments, /attachments/upload-limit"})
    @DisplayName("a refused setting says so once, right before the form that was sent")
    void aRefusedSettingSaysSoAtItsForm(String page, String action) throws Exception {
        String html = refused(page, action, Form.of("shown", Form.UNNAMED, "returnTo", page, "opState", "ON",
                "accessTokenTtl", "2h", "refreshTokenTtl", "30d", "manifestLimit", "512"));

        Matcher next = NEXT_FORM.matcher(html);
        assertThat(next.find()).isTrue();
        assertThat(next.group(1)).isEqualTo(action);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10334")
    @Test
    @DisplayName("a refused retirement of a code opens its confirmation again with the code and the reason, not the editor")
    void aRefusedRetirementOpensItsConfirmation() throws Exception {
        String name = "PLACE_" + seeds.project().code();
        codes.set(new CodeCommand("ISSUE_CATEGORY", name, "이름", "Name", null, null, 60, "ACTIVE"), TestOwners.OWNER);

        String html = refused("/codes", "/codes/state", Form.of("version", "99", "group", "ISSUE_CATEGORY", "code", name,
                "nameKo", "이름", "sortOrder", "60", "state", "INACTIVE"));

        assertThat(html).containsPattern("<dialog id=\"modal-code-state\"[^>]*data-open-on-load=\"true\"")
                .containsPattern("<dialog id=\"modal-code-editor\"[^>]*data-open-on-load=\"false\"")
                .containsPattern("id=\"code-state-summary-code\">" + name + "<")
                .containsPattern("id=\"code-state-target\" value=\"INACTIVE\"");
        assertThat(html.indexOf("data-refusal")).isGreaterThan(html.indexOf("<dialog id=\"modal-code-state\""));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10335")
    @Test
    @DisplayName("a refused form keeps the set to link with its order, the reason, and the chosen milestones that did not change")
    void aRefusedFormKeepsWhatWasChosen() throws Exception {
        Seeded project = seeds.project();
        String first = "A" + project.code();
        String second = "B" + project.code();
        sets.addSharedSet(first, "First", TestOwners.OWNER);
        sets.addSharedSet(second, "Second", TestOwners.OWNER);
        String rules = "/projects/" + project.project() + "/rules";

        assertThat(refused(rules, rules + "/sets/link", Form.of("setCode", second, "sortOrder", "7", "operationKey", "k".repeat(129))))
                .containsPattern("<option value=\"" + second + "\"\\s+selected=\"selected\"")
                .containsPattern("id=\"link-set-order\"[^>]*value=\"7\"");

        assertThat(refused("/rule-sets/" + first, "/rule-sets/" + first + "/all-projects", Form.of("allProjects", "true",
                "version", "99", "reason", "A reason to keep", "reauthToken", AdminTestSettings.TOKEN)))
                .containsPattern("<textarea id=\"toggle-reason\"[^>]*>A reason to keep</textarea>");

        seeds.milestone(project, "Spring");
        seeds.milestone(project, "Autumn");
        String same = seeds.milestoneId(project, "Spring");
        String changed = seeds.milestoneId(project, "Autumn");
        String list = "/milestones?project=" + project.project();
        MultiValueMap<String, String> chosen = Form.of("project", project.project(), "status", "CLOSED", "tab", "ACTIVE");
        chosen.add("milestoneIds", same);
        chosen.add("versions", versionOf(list, same));
        chosen.add("milestoneIds", changed);
        chosen.add("versions", "99");
        assertThat(refused(list, "/milestones/status/bulk", chosen))
                .containsPattern("value=\"" + same + "\"[^>]*checked=\"checked\"")
                .doesNotContainPattern("value=\"" + changed + "\"[^>]*checked=\"checked\"");
    }

    /** The version that the row of the milestone carries. */
    private String versionOf(String list, String milestone) throws Exception {
        Browser owner = Browser.signedIn(mvc);
        String html = owner.perform(owner.get(list)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        Matcher row = Pattern.compile("data-milestone=\"([^\"]*" + milestone + "[^\"]*)\"").matcher(html);
        assertThat(row.find()).isTrue();
        Matcher version = Pattern.compile("version&quot;:(\\d+)").matcher(row.group(1));
        assertThat(version.find()).isTrue();
        return version.group(1);
    }
}
