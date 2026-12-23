// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.admin.support.AdminTest;
import org.veridger.admin.support.Browser;
import org.veridger.admin.support.Browser.Form;
import org.veridger.admin.support.Seeds;
import org.veridger.admin.support.Seeds.Seeded;
import org.veridger.application.admin.GrantService;
import org.veridger.application.admin.GrantService.GrantCommand;
import org.veridger.domain.value.ProjectCode;
import org.veridger.domain.value.ProjectId;
import org.veridger.testing.TestOwners;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.util.MultiValueMap;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * a failed project form names the input that is wrong, with a sentence for a person: no internal field name and
 * no pattern on the page, the input marked (aria-invalid, aria-describedby) and the rule shown before anything is typed.
 */
@VeridgerKind("INT")
@AdminTest
class ProjectFormErrorsTest {

    @Autowired
    private MockMvc mvc;

    @Autowired
    private Seeds seeds;

    @Autowired
    private GrantService grants;

    @Autowired
    private JdbcClient jdbc;

    /** The start tag of the input or textarea with this id. */
    private static String field(String html, String id) {
        Matcher matcher = Pattern.compile("<(?:input|textarea)\\b[^>]*\\bid=\"" + Pattern.quote(id) + "\"[^>]*>")
                .matcher(html);
        assertThat(matcher.find()).as("the field " + id + " is on the page").isTrue();
        return matcher.group();
    }

    private String submitInvalid(MultiValueMap<String, String> fields, String language) throws Exception {
        Browser browser = Browser.signedIn(mvc);
        return browser.perform(browser.form("/projects", fields, browser.csrfOf("/projects"))
                .header(HttpHeaders.ACCEPT_LANGUAGE, language)).andExpect(status().isBadRequest())
                .andReturn().getResponse().getContentAsString();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7839")
    @Test
    @DisplayName("a code that is not in the format is marked on the code input with a sentence of the rule, in English, and the value is kept as typed")
    void codeFormatMarksTheCodeInput() throws Exception {
        String html = submitInvalid(Form.of("id", "SONAR-KOR", "code", "sonarqube-ko-translator", "title", "A title",
                "displayName", "Translator"), "en");

        assertThat(field(html, "code")).contains("aria-invalid=\"true\"").contains("aria-describedby=\"code-hint code-error\"")
                .contains("value=\"sonarqube-ko-translator\"");
        assertThat(html).contains("id=\"code-error\"")
                .contains("The code must start with an uppercase letter and may then use only uppercase letters, digits and underscores, up to 32 characters in all.")
                .contains("Some entries need a change. Check the marked fields below.")
                .contains("data-open-on-load=\"true\"");
        assertThat(field(html, "id")).doesNotContain("aria-invalid");
        assertThat(html).doesNotContain("id=\"id-error\"").doesNotContain("project_code").doesNotContain("must match");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7840")
    @Test
    @DisplayName("the same failure in Korean names the code input in Korean and shows neither the field name nor the pattern")
    void codeFormatInKorean() throws Exception {
        String html = submitInvalid(Form.of("id", "SONAR-KOR", "code", "sonarqube-ko-translator", "title", "제목",
                "displayName", "번역기"), "ko");

        assertThat(html).contains("id=\"code-error\"")
                .contains("코드는 영문 대문자로 시작해야 하고")
                .contains("고쳐야 할 입력이 있습니다")
                .doesNotContain("project_code").doesNotContain("형식이어야 합니다");
        assertThat(field(html, "code")).contains("aria-invalid=\"true\"");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7841")
    @Test
    @DisplayName("a project id that is not in the format is marked on the id input and the code input is left alone")
    void idFormatMarksTheIdInput() throws Exception {
        String html = submitInvalid(Form.of("id", "bad id", "code", "OKCODE", "title", "A title"), "en");

        assertThat(field(html, "id")).contains("aria-invalid=\"true\"").contains("aria-describedby=\"id-hint id-error\"");
        assertThat(html).contains("id=\"id-error\"")
                .contains("The project id may use only letters, digits, underscores and hyphens, up to 64 characters, with no spaces.")
                .doesNotContain("project_id").doesNotContain("must match").doesNotContain("id=\"code-error\"");
        assertThat(field(html, "code")).doesNotContain("aria-invalid");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7842")
    @Test
    @DisplayName("a required input that is left empty is marked with the sentence of the reason, not with the name of the field")
    void missingCode() throws Exception {
        String html = submitInvalid(Form.of("id", "okid", "code", "", "title", "A title"), "en");

        assertThat(field(html, "code")).contains("aria-invalid=\"true\"");
        assertThat(html).contains("id=\"code-error\"").contains("Enter a value.");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7843")
    @Test
    @DisplayName("a text that is too long is marked on its input with the limit")
    void titleTooLong() throws Exception {
        String html = submitInvalid(Form.of("id", "okid", "code", "OKCODE", "title", "x".repeat(201)), "en");

        assertThat(field(html, "title")).contains("aria-invalid=\"true\"");
        assertThat(html).contains("id=\"title-error\"").contains("Use at most 200 characters.")
                .doesNotContain("project_title");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7844")
    @Test
    @DisplayName("the add form shows the rule of the id and the code before anything is typed, with the same pattern and length as the domain rule, and marks no input")
    void rulesBeforeInput() throws Exception {
        Browser browser = Browser.signedIn(mvc);

        String html = browser.perform(browser.get("/projects").header(HttpHeaders.ACCEPT_LANGUAGE, "en"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();

        String code = field(html, "code");
        assertThat(code).contains("pattern=\"" + ProjectCode.FORMAT.pattern() + "\"").contains("maxlength=\"32\"")
                .contains("aria-describedby=\"code-hint\"").doesNotContain("aria-invalid");
        String id = field(html, "id");
        assertThat(id).contains("pattern=\"" + ProjectId.FORMAT.pattern().replace("_-]", "_\\-]") + "\"")
                .contains("maxlength=\"64\"").contains("aria-describedby=\"id-hint\"").doesNotContain("aria-invalid");
        assertThat(html).contains("id=\"code-hint\"")
                .contains("Start with an uppercase letter, then use uppercase letters, digits or underscores, up to 32 characters in all.")
                .contains("id=\"id-hint\"").doesNotContain("class=\"field-error\"");
        String korean = browser.perform(browser.get("/projects").header(HttpHeaders.ACCEPT_LANGUAGE, "ko"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(korean).contains("영문 대문자로 시작하고, 이어서 영문 대문자, 숫자, 밑줄만 쓸 수 있으며");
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
    @DisplayName("the edit form marks a description that is too long on its own textarea, says so once in its own dialog "
            + "(not again in the alerts of the page), and the add form of the same page marks nothing")
    void editFormMarksItsInput() throws Exception {
        Seeded project = seeds.project();
        Browser browser = Browser.signedIn(mvc);
        String version = jdbc.sql("SELECT version FROM project WHERE id = :id").param("id", project.project())
                .query(Long.class).single().toString();

        String html = browser.perform(browser.form("/projects/edit", Form.of("id", project.project(), "displayName",
                "Name", "title", "y".repeat(201), "version", version), browser.csrfOf("/projects"))
                .header(HttpHeaders.ACCEPT_LANGUAGE, "en")).andExpect(status().isBadRequest())
                .andReturn().getResponse().getContentAsString();

        assertThat(field(html, "edit-project-description")).contains("aria-invalid=\"true\"")
                .contains("aria-describedby=\"edit-project-description-error\"");
        assertThat(html).contains("id=\"edit-project-description-error\"").contains("Use at most 200 characters.")
                .doesNotContain("id=\"title-error\"").doesNotContain("project_title");
        assertThat(field(html, "edit-project-name")).doesNotContain("aria-invalid");
        String pageAlerts = html.substring(html.indexOf("class=\"global-alerts\""), html.indexOf("id=\"passkey-status\""));
        assertThat(pageAlerts).as("the alerts of the page above the dialog").doesNotContain("role=\"alert\"");
        assertThat(html.split("data-project-edit-error", -1)).as("one alert in the edit dialog").hasSize(2);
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
    @DisplayName("Projects page renders top active slide toggle and toggles project active state via /projects/active and /projects/edit")
    void projectsPageTogglesActiveStateAndRendersSlideFilter() throws Exception {
        Seeded project = seeds.project();
        Browser browser = Browser.signedIn(mvc);
        String csrf = browser.csrfOf("/projects");

        String initial = browser.perform(browser.get("/projects").header(HttpHeaders.ACCEPT_LANGUAGE, "ko"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(initial)
                .contains("id=\"project-active-only\"")
                .contains("role=\"switch\"")
                .contains("data-project-active-filter=\"project-rows\"")
                .contains("사용 중만 보기")
                .contains("data-project-active=\"true\"");

        // CSRF required
        browser.perform(browser.form("/projects/active", Form.of("id", project.project(), "active", "false",
                "version", "0"), null)).andExpect(status().isForbidden());

        Long v0 = jdbc.sql("SELECT version FROM project WHERE id = :id").param("id", project.project())
                .query(Long.class).single();
        browser.perform(browser.form("/projects/active", Form.of("id", project.project(), "active", "false",
                "version", Long.toString(v0)), csrf)).andExpect(redirectedUrl("/projects"));
        assertThat(jdbc.sql("SELECT active FROM project WHERE id = :id").param("id", project.project())
                .query(Integer.class).single()).isZero();

        String afterDeactivate = browser.perform(browser.get("/projects").header(HttpHeaders.ACCEPT_LANGUAGE, "ko"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(afterDeactivate).contains("data-project-active=\"false\"").contains("미사용");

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
        for (String path : List.of("/issues", "/specs", "/tasks", "/criteria", "/history", "/",
                "/milestones")) {
            String html = browser.perform(browser.get(path).header(HttpHeaders.ACCEPT_LANGUAGE, "ko"))
                    .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
            String selectBlock = selectBlockFor(html, "project");
            assertThat(selectBlock).as("selector on %s includes active projects", path)
                    .contains(activeName).contains(otherActiveName);
            assertThat(selectBlock).as("selector on %s excludes inactive project", path)
                    .doesNotContain(inactiveSeed.project()).doesNotContain(inactiveName);
        }

        // 2. Direct URL access to an inactive project renders "<displayName> (미사용/Inactive)" across all 7 routes
        for (String path : List.of("/issues?project=" + inactiveSeed.project(),
                "/specs?project=" + inactiveSeed.project(),
                "/tasks?project=" + inactiveSeed.project(),
                "/criteria?project=" + inactiveSeed.project(),
                "/milestones?project=" + inactiveSeed.project(),
                "/history?project=" + inactiveSeed.project(),
                "/?project=" + inactiveSeed.project())) {
            String koHtml = browser.perform(browser.get(path).header(HttpHeaders.ACCEPT_LANGUAGE, "ko"))
                    .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
            String selectBlock = selectBlockFor(koHtml, "project");
            assertThat(selectBlock).as("direct URL %s preserves selected value and inactive label (KO)", path)
                    .contains("value=\"" + inactiveSeed.project() + "\"")
                    .contains(inactiveName + " (미사용)");
        }
        String enIssueHtml = browser.perform(browser.get("/issues?project=" + inactiveSeed.project())
                .header(HttpHeaders.ACCEPT_LANGUAGE, "en"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(selectBlockFor(enIssueHtml, "project")).contains(inactiveName + " (Inactive)");

        String unknownIssueHtml = browser.perform(browser.get("/issues?project=no-such-project")
                .header(HttpHeaders.ACCEPT_LANGUAGE, "ko"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(selectBlockFor(unknownIssueHtml, "project"))
                .contains(">no-such-project</option>")
                .doesNotContain("no-such-project (미사용)");

        // 3. Grants page excludes inactive from #enrolled-project, session availableProjects, and the active-project count;
        // the project filter and the permission table of a session keep them
        String grantsHtml = browser.perform(browser.get("/grants").header(HttpHeaders.ACCEPT_LANGUAGE, "ko"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String enrolledSelect = selectBlockFor(grantsHtml, "enrolled-project");
        String filterSelect = selectBlockFor(grantsHtml, "grant-project-filter");
        assertThat(enrolledSelect).contains(activeName).contains(otherActiveName)
                .doesNotContain(inactiveSeed.project()).doesNotContain(inactiveName);
        assertThat(filterSelect).contains(activeName).contains(inactiveSeed.project()).contains(inactiveName + " (미사용)");

        String limitedDetail = browser.perform(browser.get("/grants").param("session", limitedAuthor)
                .header(HttpHeaders.ACCEPT_LANGUAGE, "ko")).andExpect(status().isOk()).andReturn().getResponse()
                .getContentAsString();
        String availableCsv = availableProjects(limitedDetail);
        assertThat(availableCsv.split(",")).contains(otherActiveSeed.project())
                .doesNotContain(inactiveSeed.project());

        String authorDetail = browser.perform(browser.get("/grants").param("session", Seeds.AUTHOR)
                .header(HttpHeaders.ACCEPT_LANGUAGE, "ko")).andExpect(status().isOk()).andReturn().getResponse()
                .getContentAsString();
        assertThat(authorDetail).contains("title=\"" + inactiveSeed.project() + "\">" + inactiveName + "<");

        long totalProjects = jdbc.sql("SELECT COUNT(*) FROM project").query(Long.class).single();
        long activeProjects = jdbc.sql("SELECT COUNT(*) FROM project WHERE active = 1").query(Long.class).single();
        assertThat(activeProjects).isLessThan(totalProjects);
        assertThat(grantsHtml).contains("활성 프로젝트 " + activeProjects + "개");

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
        String projectsHtml = browser.perform(browser.get("/projects").header(HttpHeaders.ACCEPT_LANGUAGE, "ko"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(projectsHtml).contains(activeName).contains(inactiveName);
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
            for (String path : List.of("/issues", "/specs", "/tasks", "/criteria", "/milestones")) {
                String koHtml = browser.perform(browser.get(path).header(HttpHeaders.ACCEPT_LANGUAGE, "ko"))
                        .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
                assertThat(koHtml).as("KO all-inactive guidance on %s", path)
                        .contains("사용 중인 프로젝트가 없습니다. 프로젝트 화면에서 사용으로 전환하거나 새 프로젝트를 추가하세요.")
                        .doesNotContain("아직 프로젝트가 없습니다.");
                String enHtml = browser.perform(browser.get(path).header(HttpHeaders.ACCEPT_LANGUAGE, "en"))
                        .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
                assertThat(enHtml).as("EN all-inactive guidance on %s", path)
                        .contains("There are no active projects. Enable or add one on the Projects page.")
                        .doesNotContain("There is no project yet.");
            }
        } finally {
            for (String id : previouslyActive) {
                jdbc.sql("UPDATE project SET active = 1 WHERE id = :id").param("id", id).update();
            }
        }
    }

    private static String selectBlockFor(String html, String id) {
        Matcher matcher = Pattern.compile("<select\\b[^>]*\\bid=\"" + Pattern.quote(id) + "\"[^>]*>.*?</select>",
                Pattern.DOTALL).matcher(html);
        assertThat(matcher.find()).as("select element #" + id + " exists").isTrue();
        return matcher.group();
    }

    /** The value of the data-available-projects attribute of {@code tagOrHtml}. */
    private static String availableProjects(String tagOrHtml) {
        String attr = "data-available-projects";
        Matcher matcher = Pattern.compile("\\b" + Pattern.quote(attr) + "=\"([^\"]*)\"").matcher(tagOrHtml);
        assertThat(matcher.find()).as("attribute " + attr + " exists").isTrue();
        return matcher.group(1);
    }
}
