// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.admin.support.AdminTest;
import org.veridger.admin.support.Browser;
import org.veridger.admin.support.Browser.Form;
import org.veridger.admin.support.Page;
import org.veridger.admin.support.Seeds;
import org.veridger.admin.support.Seeds.Seeded;
import org.veridger.application.admin.GrantService;
import org.veridger.application.admin.GrantService.GrantCommand;
import org.veridger.domain.value.ProjectCode;
import org.veridger.domain.value.ProjectId;
import org.veridger.testing.TestOwners;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.util.MultiValueMap;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.testplatform.database.TestSql;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * a failed project form names the input that is wrong, with a sentence for a person: no internal field name and
 * no pattern on the page. How the input is marked and the rule that the form shows are tested with the components
 * (frontend/test).
 */
@VeridgerKind("INT")
@AdminTest
@RequiredArgsConstructor
class ProjectFormErrorsTest {

    private final MockMvc mvc;

    private final Seeds seeds;

    private final GrantService grants;

    private final TestSql jdbc;

    private Page submitInvalid(MultiValueMap<String, String> fields, String language) throws Exception {
        Browser browser = Browser.signedIn(mvc);
        return Page.of(browser.perform(browser.form("/projects", fields, browser.csrfOf("/projects"))
                .header(HttpHeaders.ACCEPT_LANGUAGE, language)).andExpect(status().isBadRequest()));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7839")
    @Test
    @DisplayName("a code that is not in the format is marked on the code input with a sentence of the rule, in English, and the value is kept as typed")
    void codeFormatMarksTheCodeInput() throws Exception {
        Page page = submitInvalid(Form.of("id", "SONAR-KOR", "code", "sonarqube-ko-translator", "title", "A title",
                "displayName", "Translator"), "en");

        assertThat(page.fieldErrors()).containsExactly(Map.entry("code",
                "The code must start with an uppercase letter and may then use only uppercase letters, digits and underscores, up to 32 characters in all. Example: PG_LEDGER."));
        assertThat(page.refusal()).contains("Some entries need a change. Check the marked fields below.");
        assertThat(page.text("/projectForm/code")).isEqualTo("sonarqube-ko-translator");
        assertThat(page.text("/projectForm/id")).isEqualTo("SONAR-KOR");
        assertThat(page.text("/projectForm/title")).isEqualTo("A title");
        assertThat(page.everything()).doesNotContain("project_code", "must match");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7840")
    @Test
    @DisplayName("the same failure in Korean names the code input in Korean and shows neither the field name nor the pattern")
    void codeFormatInKorean() throws Exception {
        Page page = submitInvalid(Form.of("id", "SONAR-KOR", "code", "sonarqube-ko-translator", "title", "제목",
                "displayName", "번역기"), "ko");

        assertThat(page.fieldErrors()).containsOnlyKeys("code");
        assertThat(page.fieldErrors().get("code")).contains("코드는 영문 대문자로 시작해야 하고");
        assertThat(page.refusal()).contains("고쳐야 할 입력이 있습니다");
        assertThat(page.everything()).doesNotContain("project_code", "형식이어야 합니다");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7841")
    @Test
    @DisplayName("a project id that is not in the format is marked on the id input and the code input is left alone")
    void idFormatMarksTheIdInput() throws Exception {
        Page page = submitInvalid(Form.of("id", "bad id", "code", "OKCODE", "title", "A title"), "en");

        assertThat(page.fieldErrors()).containsExactly(Map.entry("id",
                "The project id may use only letters, digits, underscores and hyphens, up to 64 characters, with no spaces."));
        assertThat(page.everything()).doesNotContain("project_id", "must match");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7842")
    @Test
    @DisplayName("a required input that is left empty is marked with the sentence of the reason, not with the name of the field")
    void missingCode() throws Exception {
        Page page = submitInvalid(Form.of("id", "okid", "code", "", "title", "A title"), "en");

        assertThat(page.fieldErrors()).containsEntry("code", "Enter a value.");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7843")
    @Test
    @DisplayName("a text that is too long is marked on its input with the limit")
    void titleTooLong() throws Exception {
        Page page = submitInvalid(Form.of("id", "okid", "code", "OKCODE", "title", "x".repeat(201)), "en");

        assertThat(page.fieldErrors()).containsEntry("title", "Use at most 200 characters.");
        assertThat(page.everything()).doesNotContain("project_title");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10644")
    @Test
    @DisplayName("the domain rules of a project id and code are the patterns that the add form states")
    void patternsOfIdAndCode() {
        assertThat(ProjectCode.FORMAT.pattern()).isEqualTo("[A-Z][A-Z0-9_]{0,31}");
        assertThat(ProjectId.FORMAT.pattern()).isEqualTo("[A-Za-z0-9_-]{1,64}");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7845")
    @Test
    @DisplayName("a valid project is still added, and a code in upper case is kept as it is typed (the form never changes the value)")
    void validProjectIsAdded() throws Exception {
        long unique = System.nanoTime();
        String id = "fe" + unique;
        String code = "FE" + unique;
        Browser browser = Browser.signedIn(mvc);

        browser.perform(browser.form("/projects", Form.of("id", id, "code", code, "title", "A title"),
                browser.csrfOf("/projects"))).andExpect(redirectedUrl("/projects"));

        assertThat(jdbc.sql("SELECT code FROM project WHERE id = :id").param("id", id).query(String.class).single())
                .isEqualTo(code);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7846")
    @Test
    @DisplayName("the edit form gets a description that is too long marked on its own input and keeps what was typed")
    void editFormMarksItsInput() throws Exception {
        Seeded project = seeds.project();
        Browser browser = Browser.signedIn(mvc);
        String version = jdbc.sql("SELECT version FROM project WHERE id = :id").param("id", project.project())
                .query(Long.class).single().toString();

        Page page = Page.of(browser.perform(browser.form("/projects/edit", Form.of("id", project.project(), "displayName",
                "Name", "title", "y".repeat(201), "version", version), browser.csrfOf("/projects"))
                .header(HttpHeaders.ACCEPT_LANGUAGE, "en")).andExpect(status().isBadRequest()));

        assertThat(page.fieldErrors()).containsExactly(Map.entry("title", "Use at most 200 characters."));
        assertThat(page.text("/editForm/title")).hasSize(201);
        assertThat(page.everything()).doesNotContain("project_title");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7847")
    @Test
    @DisplayName("a script client that sends the same form still gets the problem detail with the path and the reason, unchanged")
    void scriptClientKeepsTheProblemDetail() throws Exception {
        Browser browser = Browser.signedIn(mvc);

        String body = browser.perform(browser.form("/projects", Form.of("id", "okid", "code", "abc", "title", "t"),
                browser.csrfOf("/projects")).accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isBadRequest()).andReturn().getResponse().getContentAsString();

        assertThat(body).contains("\"code\":\"VALIDATION_FAILED\"").contains("project_code");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7848")
    @Test
    @DisplayName("a project is turned inactive and active again with /projects/active and /projects/edit, and the list says which state it is in")
    void projectsPageTogglesActiveState() throws Exception {
        Seeded project = seeds.project();
        Browser browser = Browser.signedIn(mvc);
        String csrf = browser.csrfOf("/projects");

        assertThat(browser.page("/projects").entry("/projects", "/id", project.project()).path("active").booleanValue(false))
                .isTrue();

        Long v0 = jdbc.sql("SELECT version FROM project WHERE id = :id").param("id", project.project())
                .query(Long.class).single();
        browser.perform(browser.form("/projects/active", Form.of("id", project.project(), "active", "false",
                "version", Long.toString(v0)), csrf)).andExpect(redirectedUrl("/projects"));
        assertThat(jdbc.sql("SELECT active FROM project WHERE id = :id").param("id", project.project())
                .query(Integer.class).single()).isZero();

        assertThat(browser.page("/projects").entry("/projects", "/id", project.project()).path("active").booleanValue(true))
                .isFalse();

        Long v1 = jdbc.sql("SELECT version FROM project WHERE id = :id").param("id", project.project())
                .query(Long.class).single();
        browser.perform(browser.form("/projects/edit", Form.of("id", project.project(), "displayName", "Reactivated",
                "title", "Updated title", "active", "true", "version", Long.toString(v1)), csrf))
                .andExpect(redirectedUrl("/projects"));
        assertThat(jdbc.sql("SELECT active FROM project WHERE id = :id").param("id", project.project())
                .query(Integer.class).single()).isEqualTo(1);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7849")
    @Test
    @DisplayName("Inactive projects are excluded from console filter, version, and grant-add dropdowns while kept for direct URLs, revocation, and /projects")
    void inactiveProjectsExcludedFromFilterAndGrantAddDropdowns() throws Exception {
        Seeded activeSeed = seeds.project();
        Seeded otherActiveSeed = seeds.project();
        Seeded inactiveSeed = seeds.project();
        Browser browser = Browser.signedIn(mvc);
        String activeName = "ActiveFilterDisplay-" + activeSeed.code();
        String otherActiveName = "OtherActiveDisplay-" + otherActiveSeed.code();
        String inactiveName = "InactiveFilterDisplay-" + inactiveSeed.code();

        Long activeVersion = jdbc.sql("SELECT version FROM project WHERE id = :id")
                .param("id", activeSeed.project()).query(Long.class).single();
        browser.perform(browser.form("/projects/edit", Form.of("id", activeSeed.project(), "displayName", activeName,
                "title", "Active", "active", "true", "version", Long.toString(activeVersion)),
                browser.csrfOf("/projects"))).andExpect(redirectedUrl("/projects"));

        Long otherActiveVersion = jdbc.sql("SELECT version FROM project WHERE id = :id")
                .param("id", otherActiveSeed.project()).query(Long.class).single();
        browser.perform(browser.form("/projects/edit", Form.of("id", otherActiveSeed.project(),
                "displayName", otherActiveName, "title", "Other Active", "active", "true",
                "version", Long.toString(otherActiveVersion)), browser.csrfOf("/projects")))
                .andExpect(redirectedUrl("/projects"));

        Long inactiveVersion = jdbc.sql("SELECT version FROM project WHERE id = :id")
                .param("id", inactiveSeed.project()).query(Long.class).single();
        browser.perform(browser.form("/projects/edit", Form.of("id", inactiveSeed.project(), "displayName", inactiveName,
                "title", "Inactive", "active", "false", "version", Long.toString(inactiveVersion)),
                browser.csrfOf("/projects"))).andExpect(redirectedUrl("/projects"));

        // Grant a dedicated session ONLY activeSeed so its card's "+ Add project permissions" button offers
        // otherActiveSeed while excluding inactiveSeed.
        String limitedAuthor = "codex:active-filter-" + activeSeed.code().toLowerCase(Locale.ROOT);
        grants.grant(new GrantCommand(limitedAuthor, activeSeed.project(), List.of("issue_create"), null, null),
                TestOwners.OWNER);

        // 1. Filter & milestone selectors exclude the inactive project
        for (String path : List.of("/issues", "/specs", "/tasks", "/history", "/milestones")) {
            Page page = browser.page(path);
            assertThat(page.texts("/choice/projects", "/id")).as("selector on %s", path)
                    .contains(activeSeed.project(), otherActiveSeed.project()).doesNotContain(inactiveSeed.project());
            assertThat(page.texts("/choice/projects", "/displayName")).contains(activeName, otherActiveName);
        }
        Page overview = browser.page("/");
        assertThat(overview.entry("/overview/projects", "/id", inactiveSeed.project()).path("active").booleanValue(true))
                .as("the selector of the overview leaves it out by this").isFalse();
        assertThat(overview.entry("/overview/projects", "/id", activeSeed.project()).path("active").booleanValue(false))
                .isTrue();

        // 2. Direct URL access to an inactive project keeps it selected and tells that it is inactive
        for (String path : List.of("/issues", "/specs", "/tasks", "/milestones", "/history")) {
            Page page = browser.page(path + "?project=" + inactiveSeed.project());
            assertThat(page.text("/choice/selected")).as(path).isEqualTo(inactiveSeed.project());
            assertThat(page.flag("/choice/selectedInactive")).as(path).isTrue();
            assertThat(page.text("/choice/selectedLabel")).as(path).isEqualTo(inactiveName);
        }
        assertThat(browser.page("/?project=" + inactiveSeed.project()).text("/overview/project"))
                .isEqualTo(inactiveSeed.project());

        Page unknown = browser.page("/issues?project=no-such-project");
        assertThat(unknown.text("/choice/selected")).isEqualTo("no-such-project");
        assertThat(unknown.flag("/choice/selectedInactive")).isFalse();

        // 3. Grants page excludes inactive from the projects to grant and the session's available projects;
        // the project filter and the permissions of a session keep them
        Page grantsPage = browser.page("/grants");
        assertThat(grantsPage.texts("/choice/projects", "/id"))
                .contains(activeSeed.project(), otherActiveSeed.project()).doesNotContain(inactiveSeed.project());
        assertThat(grantsPage.entry("/filterProjects", "/id", inactiveSeed.project()).path("active").booleanValue(true))
                .isFalse();

        Page limited = browser.page("/grants?session={session}", limitedAuthor);
        assertThat(limited.texts("/sessionDetail/card/availableProjects", "")).contains(otherActiveSeed.project())
                .doesNotContain(inactiveSeed.project());

        Page author = browser.page("/grants?session={session}", Seeds.AUTHOR);
        assertThat(author.texts("/sessionDetail/card/projects", "/project")).contains(inactiveSeed.project());
        assertThat(author.text("/projectNames/" + inactiveSeed.project())).isEqualTo(inactiveName);

        long totalProjects = jdbc.sql("SELECT COUNT(*) FROM project").query(Long.class).single();
        long activeProjects = jdbc.sql("SELECT COUNT(*) FROM project WHERE active = 1").query(Long.class).single();
        assertThat(activeProjects).isLessThan(totalProjects);
        assertThat(grantsPage.at("/choice/projects").size()).isEqualTo((int) activeProjects);

        // 4. /api/overview JSON preserves all projects (active and inactive)
        String overviewJson = browser.perform(browser.get("/api/overview").accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        JsonNode root = new ObjectMapper().readTree(overviewJson);
        JsonNode projectsNode = root.get("projects");
        assertThat(projectsNode.isArray()).isTrue();
        int activeIndex = -1;
        int inactiveIndex = -1;
        for (int i = 0; i < projectsNode.size(); i++) {
            JsonNode node = projectsNode.get(i);
            String id = node.get("id").stringValue();
            if (activeSeed.project().equals(id)) {
                assertThat(node.get("code").stringValue()).isEqualTo(activeSeed.code());
                activeIndex = i;
            } else if (inactiveSeed.project().equals(id)) {
                assertThat(node.get("code").stringValue()).isEqualTo(inactiveSeed.code());
                inactiveIndex = i;
            }
        }
        assertThat(activeIndex).isNotNegative();
        assertThat(inactiveIndex).isGreaterThan(activeIndex);

        // 5. Projects management page still shows both
        assertThat(browser.page("/projects").texts("/projects", "/displayName")).contains(activeName, inactiveName);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7850")
    @Test
    @DisplayName("Console pages show all-inactive guidance instead of no-projects guidance when only inactive projects exist")
    void allInactiveProjectsShowEnableGuidance() throws Exception {
        seeds.project();
        List<@Nullable String> previouslyActive = jdbc.sql("SELECT id FROM project WHERE active = 1").query(String.class).list();
        assertThat(previouslyActive).isNotEmpty();
        Browser browser = Browser.signedIn(mvc);
        jdbc.sql("UPDATE project SET active = 0 WHERE active = 1").update();
        try {
            for (String path : List.of("/issues", "/specs", "/tasks", "/milestones")) {
                Page page = browser.page(path);
                assertThat(page.flag("/choice/hasInactiveProjects")).as(path).isTrue();
                assertThat(page.text("/choice/selected")).as("no project is chosen on %s", path).isNull();
            }
        } finally {
            for (String id : previouslyActive) {
                jdbc.sql("UPDATE project SET active = 1 WHERE id = :id").param("id", id).update();
            }
        }
    }
}
