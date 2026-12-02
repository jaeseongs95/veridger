// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.admin.support.AdminTest;
import org.veridger.admin.support.Browser;
import org.veridger.admin.support.Browser.Form;
import org.veridger.admin.support.Seeds;
import org.veridger.admin.support.Seeds.Seeded;
import org.veridger.domain.value.ProjectCode;
import org.veridger.domain.value.ProjectId;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.util.MultiValueMap;

/**
 * I-0125: a failed project form names the input that is wrong, with a sentence for a person: no internal field name and
 * no pattern on the page, the input marked (aria-invalid, aria-describedby) and the rule shown before anything is typed.
 */
@AdminTest
class ProjectFormErrorsTest {

    @Autowired
    private MockMvc mvc;

    @Autowired
    private Seeds seeds;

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

    @Test
    @DisplayName("I0125-01: a code that is not in the format is marked on the code input with a sentence of the rule, in English, and the value is kept as typed")
    void i0125_01_codeFormatMarksTheCodeInput() throws Exception {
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

    @Test
    @DisplayName("I0125-02: the same failure in Korean names the code input in Korean and shows neither the field name nor the pattern")
    void i0125_02_codeFormatInKorean() throws Exception {
        String html = submitInvalid(Form.of("id", "SONAR-KOR", "code", "sonarqube-ko-translator", "title", "제목",
                "displayName", "번역기"), "ko");

        assertThat(html).contains("id=\"code-error\"")
                .contains("코드는 영문 대문자로 시작해야 하고")
                .contains("고쳐야 할 입력이 있습니다")
                .doesNotContain("project_code").doesNotContain("형식이어야 합니다");
        assertThat(field(html, "code")).contains("aria-invalid=\"true\"");
    }

    @Test
    @DisplayName("I0125-03: a project id that is not in the format is marked on the id input and the code input is left alone")
    void i0125_03_idFormatMarksTheIdInput() throws Exception {
        String html = submitInvalid(Form.of("id", "bad id", "code", "OKCODE", "title", "A title"), "en");

        assertThat(field(html, "id")).contains("aria-invalid=\"true\"").contains("aria-describedby=\"id-hint id-error\"");
        assertThat(html).contains("id=\"id-error\"")
                .contains("The project id may use only letters, digits, underscores and hyphens, up to 64 characters, with no spaces.")
                .doesNotContain("project_id").doesNotContain("must match").doesNotContain("id=\"code-error\"");
        assertThat(field(html, "code")).doesNotContain("aria-invalid");
    }

    @Test
    @DisplayName("I0125-04: a required input that is left empty is marked with the sentence of the reason, not with the name of the field")
    void i0125_04_missingCode() throws Exception {
        String html = submitInvalid(Form.of("id", "okid", "code", "", "title", "A title"), "en");

        assertThat(field(html, "code")).contains("aria-invalid=\"true\"");
        assertThat(html).contains("id=\"code-error\"").contains("Enter a value.");
    }

    @Test
    @DisplayName("I0125-05: a text that is too long is marked on its input with the limit")
    void i0125_05_titleTooLong() throws Exception {
        String html = submitInvalid(Form.of("id", "okid", "code", "OKCODE", "title", "x".repeat(201)), "en");

        assertThat(field(html, "title")).contains("aria-invalid=\"true\"");
        assertThat(html).contains("id=\"title-error\"").contains("Use at most 200 characters.")
                .doesNotContain("project_title");
    }

    @Test
    @DisplayName("I0125-06: the add form shows the rule of the id and the code before anything is typed, with the same pattern and length as the domain rule, and marks no input")
    void i0125_06_rulesBeforeInput() throws Exception {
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

    @Test
    @DisplayName("I0125-07: a valid project is still added, and a code in upper case is kept as it is typed (the form never changes the value)")
    void i0125_07_validProjectIsAdded() throws Exception {
        long unique = System.nanoTime();
        String id = "fe" + unique;
        String code = "FE" + unique;
        Browser browser = Browser.signedIn(mvc);

        browser.perform(browser.form("/projects", Form.of("id", id, "code", code, "title", "A title"),
                browser.csrfOf("/projects"))).andExpect(redirectedUrl("/projects"));

        assertThat(jdbc.sql("SELECT code FROM project WHERE id = :id").param("id", id).query(String.class).single())
                .isEqualTo(code);
    }

    @Test
    @DisplayName("I0125-08: the edit form marks a description that is too long on its own textarea and the add form of the same page marks nothing")
    void i0125_08_editFormMarksItsInput() throws Exception {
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
    }

    @Test
    @DisplayName("I0125-09: a script client that sends the same form still gets the problem detail with the path and the reason, unchanged")
    void i0125_09_scriptClientKeepsTheProblemDetail() throws Exception {
        Browser browser = Browser.signedIn(mvc);

        String body = browser.perform(browser.form("/projects", Form.of("id", "okid", "code", "abc", "title", "t"),
                browser.csrfOf("/projects")).accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isBadRequest()).andReturn().getResponse().getContentAsString();

        assertThat(body).contains("\"code\":\"VALIDATION_FAILED\"").contains("project_code");
    }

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

    @Test
    @DisplayName("Inactive projects are excluded from console filter, version, and grant-add dropdowns while kept for direct URLs, revocation, and /projects")
    void inactiveProjectsExcludedFromFilterAndGrantAddDropdowns() throws Exception {
        Seeded activeSeed = seeds.project();
        Seeded inactiveSeed = seeds.project();
        Browser browser = Browser.signedIn(mvc);
        String activeName = "ActiveFilterDisplay-" + activeSeed.code();
        String inactiveName = "InactiveFilterDisplay-" + inactiveSeed.code();

        Long activeVersion = jdbc.sql("SELECT version FROM project WHERE id = :id")
                .param("id", activeSeed.project()).query(Long.class).single();
        browser.perform(browser.form("/projects/edit", Form.of("id", activeSeed.project(), "displayName", activeName,
                "title", "Active", "active", "true", "version", Long.toString(activeVersion)),
                browser.csrfOf("/projects"))).andExpect(redirectedUrl("/projects"));

        Long inactiveVersion = jdbc.sql("SELECT version FROM project WHERE id = :id")
                .param("id", inactiveSeed.project()).query(Long.class).single();
        browser.perform(browser.form("/projects/edit", Form.of("id", inactiveSeed.project(), "displayName", inactiveName,
                "title", "Inactive", "active", "false", "version", Long.toString(inactiveVersion)),
                browser.csrfOf("/projects"))).andExpect(redirectedUrl("/projects"));

        // 1. Filter & version selectors exclude the inactive project
        for (String path : java.util.List.of("/issues", "/specs", "/tasks", "/criteria", "/history", "/",
                "/projects/versions")) {
            String html = browser.perform(browser.get(path).header(HttpHeaders.ACCEPT_LANGUAGE, "ko"))
                    .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
            String selectBlock = selectBlockFor(html, "/".equals(path) || "/history".equals(path)
                    || "/issues".equals(path) || "/specs".equals(path) || "/tasks".equals(path)
                    || "/criteria".equals(path) ? "project" : "version-project");
            assertThat(selectBlock).as("selector on %s includes active project", path).contains(activeName);
            assertThat(selectBlock).as("selector on %s excludes inactive project", path)
                    .doesNotContain(inactiveSeed.project()).doesNotContain(inactiveName);
        }

        // 2. Direct URL access to an inactive project keeps rendering cleanly
        for (String path : java.util.List.of("/issues?project=" + inactiveSeed.project(),
                "/history?project=" + inactiveSeed.project(),
                "/?project=" + inactiveSeed.project(),
                "/projects/versions?project=" + inactiveSeed.project())) {
            String html = browser.perform(browser.get(path).header(HttpHeaders.ACCEPT_LANGUAGE, "ko"))
                    .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
            assertThat(html).as("direct URL %s preserves selected value", path).contains(inactiveSeed.project());
        }

        // 3. Grants page excludes inactive from enrolled-project & availableProjects, preserves in revoke-project and session cards
        String grantsHtml = browser.perform(browser.get("/grants").header(HttpHeaders.ACCEPT_LANGUAGE, "ko"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String enrolledSelect = selectBlockFor(grantsHtml, "enrolled-project");
        String revokeSelect = selectBlockFor(grantsHtml, "revoke-project");
        assertThat(enrolledSelect).contains(activeName).doesNotContain(inactiveSeed.project()).doesNotContain(inactiveName);
        assertThat(revokeSelect).contains(activeName).contains(inactiveSeed.project()).contains(inactiveName + " (미사용)");
        assertThat(grantsHtml).contains(inactiveName);

        // 4. Projects management page still shows both
        String projectsHtml = browser.perform(browser.get("/projects").header(HttpHeaders.ACCEPT_LANGUAGE, "ko"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(projectsHtml).contains(activeName).contains(inactiveName);
    }

    private static String selectBlockFor(String html, String id) {
        Matcher matcher = Pattern.compile("<select\\b[^>]*\\bid=\"" + Pattern.quote(id) + "\"[^>]*>.*?</select>",
                Pattern.DOTALL).matcher(html);
        assertThat(matcher.find()).as("select element #" + id + " exists").isTrue();
        return matcher.group();
    }
}
