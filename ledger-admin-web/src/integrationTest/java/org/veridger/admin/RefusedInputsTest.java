// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.Objects;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultMatcher;
import org.springframework.util.MultiValueMap;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.admin.support.AdminTest;
import org.veridger.admin.support.Browser;
import org.veridger.admin.support.Browser.Form;
import org.veridger.admin.support.RefusedInput;
import org.veridger.admin.support.Seeds;
import org.veridger.admin.support.Seeds.Seeded;
import org.veridger.application.admin.GrantService;
import org.veridger.application.admin.GrantService.GrantCommand;
import org.veridger.application.admin.ProjectAttributeService;
import org.veridger.application.write.TestCaseSaveCommand;
import org.veridger.domain.model.ProjectAttrInput;
import org.veridger.testing.TestOwners;
import org.veridger.testplatform.database.TestSql;

/**
 * The forms that come back after a refusal: the input to change is marked and names the sentence that tells what is wrong with it.
 */
@VeridgerKind("INT")
@AdminTest
@RequiredArgsConstructor
class RefusedInputsTest {

    private static final String REQUIRED = "Enter a value.";

    private final MockMvc mvc;
    private final Seeds seeds;
    private final GrantService grants;
    private final ProjectAttributeService attributes;
    private final TestSql jdbc;

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9767")
    @Test
    @DisplayName("an edit of a test case with an emptied title or purpose is refused at that input and saves nothing; an optional "
            + "text that is emptied is cleared")
    void anEmptiedTitleOrPurposeOfATestCaseIsRefused() throws Exception {
        Browser owner = Browser.signedIn(mvc);
        Seeded project = projectWithTests();
        String page = addCase(owner, project);
        String id = page.substring("/tests/".length());

        assertThat(RefusedInput.of(refused(owner, page, page + "/edit", edit(project, "   ", "Another purpose"),
                status().isBadRequest()))).containsExactly(new RefusedInput("edit-tc-title", REQUIRED));
        assertThat(RefusedInput.of(refused(owner, page, page + "/edit", edit(project, "Another title", ""),
                status().isBadRequest()))).containsExactly(new RefusedInput("edit-tc-purpose", REQUIRED));
        assertThat(stored(id)).isEqualTo("Title kept/Purpose kept/Steps kept/0");

        owner.perform(owner.form(page + "/edit", edit(project, "Another title", "Another purpose"),
                owner.csrfOf(page))).andExpect(status().is3xxRedirection());
        assertThat(stored(id)).isEqualTo("Another title/Another purpose/-/1");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9768")
    @Test
    @DisplayName("a specification that a test case cannot be linked to is refused on the page of the case: a text that is no id at "
            + "its input, an unknown id in the alert of the page with the id kept, and so is a link of a milestone")
    void aRefusedLinkOfATestCaseIsShownOnItsPage() throws Exception {
        Browser owner = Browser.signedIn(mvc);
        Seeded project = projectWithTests();
        String page = addCase(owner, project);
        String unknown = project.code() + "-S-9999";

        assertThat(RefusedInput.of(refused(owner, page, page + "/specs", Form.of("specId", "no id", "operationKey",
                UUID.randomUUID().toString()), status().isBadRequest())))
                .containsExactly(new RefusedInput("link-spec",
                        "must be an id of 1 to 120 characters without whitespace or control characters"));
        assertThat(refused(owner, page, page + "/specs", Form.of("specId", unknown, "operationKey",
                UUID.randomUUID().toString()), status().isNotFound()))
                .containsPattern("role=\"alert\"[^>]*>\\s*<div class=\"alert-title\">Could not save the form</div>\\s*<p>[^<]*" + unknown)
                .containsPattern("id=\"link-spec\"[^>]*value=\"" + unknown + "\"");
        assertThat(refused(owner, page, page + "/milestones", Form.of("milestoneId", "ms-unknown", "operationKey",
                UUID.randomUUID().toString()), status().is4xxClientError()))
                .contains("<div class=\"alert-title\">Could not save the form</div>");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10281")
    @Test
    @DisplayName("a new test case with more milestones than it can have is refused at the group of the milestones, which names its "
            + "sentence")
    void tooManyMilestonesAreMarkedAtTheirGroup() throws Exception {
        Browser owner = Browser.signedIn(mvc);
        Seeded project = projectWithTests();
        seeds.milestone(project, "First");
        MultiValueMap<String, String> form = Form.of("project", project.project(), "kind", "UNIT", "title", "Too many",
                "purpose", "Linked to too many milestones", "operationKey", UUID.randomUUID().toString());
        for (int i = 0; i <= TestCaseSaveCommand.MAX_MILESTONES; i++) {
            form.add("milestoneIds", "ms-" + i);
        }

        String refused = refused(owner, "/tests/new?project=" + project.project(), "/tests", form, status().isBadRequest());

        assertThat(refused).containsPattern("<fieldset(?=[^>]*aria-invalid=\"true\")"
                        + "(?=[^>]*aria-describedby=\"case-milestoneIds-error\")[^>]*>")
                .containsPattern("<p id=\"case-milestoneIds-error\" class=\"field-error\">[^<]+</p>");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9769")
    @Test
    @DisplayName("a refused edit of a milestone is told on the page of the milestones")
    void aRefusedEditOfAMilestoneIsTold() throws Exception {
        Browser owner = Browser.signedIn(mvc);
        Seeded project = seeds.project();
        seeds.milestone(project, "First");
        seeds.milestone(project, "Second");

        assertThat(refused(owner, "/milestones?project=" + project.project(), "/milestones/edit", Form.of("project",
                project.project(), "milestoneId", seeds.milestoneId(project, "Second"), "version", "0", "name", "First"),
                status().isConflict())).contains("<div class=\"alert-title\">Could not save the form</div>");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9770")
    @Test
    @DisplayName("a refused form is told once and in words: a code with an unknown state is marked at the state, the lifetimes of "
            + "the tokens raise one alert, and revoking without a selected connection asks for one")
    void aRefusedFormIsToldOnceAndInWords() throws Exception {
        Browser owner = Browser.signedIn(mvc);

        assertThat(RefusedInput.of(refused(owner, "/codes", "/codes", Form.of("group", "ISSUE_CATEGORY", "code", "REFUSED",
                "nameKo", "거절", "sortOrder", "1", "state", "NOPE"), status().isBadRequest())))
                .extracting(RefusedInput::id).containsExactly("state");
        String lifetimes = refused(owner, "/oauth", "/oauth/token-policy", Form.of("accessTokenTtl", "6h",
                "refreshTokenTtl", "6h", "shown", owner.shown("/oauth", "/oauth/token-policy")), status().isBadRequest());
        assertThat(RefusedInput.of(lifetimes)).isNotEmpty();
        assertThat(lifetimes).doesNotContainPattern("class=\"field-error\"[^>]*role=\"alert\"")
                .containsOnlyOnce("<div class=\"alert-title\">Could not save the form</div>");
        assertThat(refused(owner, "/oauth", "/oauth/grants/revoke-selected", Form.of("returnTo", "/oauth?tab=connections"),
                status().isBadRequest())).contains("Select at least one connection to revoke.").doesNotContain("family_ids");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9771")
    @Test
    @DisplayName("the dialogs of the grants page mark the input to change: an alias of spaces, an expiry that is no time, a preset "
            + "without a name and one whose name is taken")
    void theGrantDialogsMarkTheirInputs() throws Exception {
        Browser owner = Browser.signedIn(mvc);
        Seeded project = seeds.project();
        String author = "claude:refused-" + UUID.randomUUID();
        grants.grant(new GrantCommand(author, project.project(), List.of("issue_create"), null, null), TestOwners.OWNER);
        String preset = "Refused " + UUID.randomUUID();
        owner.perform(owner.form("/grants/presets", Form.of("name", preset, "scopes", "read"), owner.csrfOf("/grants")))
                .andExpect(status().is3xxRedirection());

        assertThat(RefusedInput.of(refused(owner, "/grants", "/grants/alias", Form.of("author", author, "alias", "  "),
                status().isBadRequest()))).containsExactly(new RefusedInput("session-alias-name", REQUIRED));
        assertThat(RefusedInput.of(refused(owner, "/grants", "/grants/sync", Form.of("author", author, "project",
                project.project(), "scopes", "issue_create", "expiresAt", "soon"), status().isBadRequest())))
                .extracting(RefusedInput::id).containsExactly("edit-scopes-expires");
        assertThat(RefusedInput.of(refused(owner, "/grants", "/grants/author", Form.of("author", author, "alias", "Named", "shownAlias", Form.UNNAMED,
                "project", project.project(), "scopes", "task_create", "expiresAt", "soon"), status().isBadRequest())))
                .extracting(RefusedInput::id).containsExactly("enrolled-expires");
        assertThat(RefusedInput.of(refused(owner, "/grants", "/grants/presets", Form.of("name", " ", "scopes", "read"),
                status().isBadRequest()))).containsExactly(new RefusedInput("preset-editor-name", REQUIRED));
        assertThat(RefusedInput.of(refused(owner, "/grants", "/grants/presets", Form.of("name", preset, "scopes", "read"),
                status().isConflict()))).containsExactly(
                        new RefusedInput("preset-editor-name",
                                "The same name, code or ID exists already, so nothing was saved. Enter another one."));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9772")
    @Test
    @DisplayName("the code editor marks a code that is not in the format and a Korean name of spaces")
    void theCodeEditorMarksItsInputs() throws Exception {
        Browser owner = Browser.signedIn(mvc);

        assertThat(RefusedInput.of(refused(owner, "/codes", "/codes", Form.of("group", "ISSUE_CATEGORY", "code", "bad code",
                "nameKo", "이름"), status().isBadRequest()))).extracting(RefusedInput::id).containsExactly("code");
        assertThat(RefusedInput.of(refused(owner, "/codes", "/codes", Form.of("group", "ISSUE_CATEGORY", "code", "REFUSED",
                "nameKo", "  "), status().isBadRequest()))).containsExactly(new RefusedInput("nameKo", REQUIRED));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9773")
    @Test
    @DisplayName("a change of state whose reason is too short is marked at the reason")
    void aShortReasonOfAChangeOfStateIsMarked() throws Exception {
        Browser owner = Browser.signedIn(mvc);
        String page = "/issues/" + seeds.issue(seeds.project(), "Issue whose state is changed");

        assertThat(RefusedInput.of(refused(owner, page, page + "/status", Form.of("version", "1", "to", "IN_PROGRESS",
                "reason", "short", "operationKey", UUID.randomUUID().toString()), status().isBadRequest())))
                .containsExactly(new RefusedInput("status-reason", "Use 10 to 1000 characters."));
    }

    private Seeded projectWithTests() {
        Seeded project = seeds.project();
        attributes.set(project.project(), List.of(new ProjectAttrInput("test_cases", List.of("Y"), null)), null,
                TestOwners.OWNER);
        return project;
    }

    /** Adds a test case with a title, a purpose and steps on the page and returns the address of its page. */
    private static String addCase(Browser owner, Seeded project) throws Exception {
        return Objects.requireNonNull(owner.perform(owner.form("/tests", Form.of("project", project.project(), "kind", "UNIT",
                "title", "Title kept", "purpose", "Purpose kept", "steps", "Steps kept", "operationKey",
                UUID.randomUUID().toString()),
                owner.csrfOf("/tests/new?project=" + project.project()))).andExpect(status().is3xxRedirection()).andReturn()
                .getResponse().getRedirectedUrl());
    }

    private static MultiValueMap<String, String> edit(Seeded project, String title, String purpose) {
        return Form.of("projectId", project.project(), "expectedVersion", "0", "title", title, "purpose", purpose, "steps",
                "", "state", "ACTIVE", "operationKey", UUID.randomUUID().toString());
    }

    private String stored(String id) {
        return jdbc.sql("SELECT title || '/' || purpose || '/' || COALESCE(steps, '-') || '/' || version FROM test_case "
                + "WHERE id = :id").param("id", id).query(String.class).single();
    }

    /** The English page that answers the form with {@code refusal}. */
    private static String refused(Browser owner, String page, String uri, MultiValueMap<String, String> form,
            ResultMatcher refusal) throws Exception {
        return owner.perform(owner.form(uri, form, owner.csrfOf(page)).header(HttpHeaders.ACCEPT_LANGUAGE, "en"))
                .andExpect(refusal).andReturn().getResponse().getContentAsString();
    }
}
