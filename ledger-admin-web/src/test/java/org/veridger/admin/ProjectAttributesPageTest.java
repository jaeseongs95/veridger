// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.admin.support.AdminTest;
import org.veridger.admin.support.Browser;
import org.veridger.admin.support.Browser.Form;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.util.MultiValueMap;

/**
 * The project attributes on the console: the page of the definitions ({@code /project-attributes}), the attribute inputs of the
 * project forms and the attribute columns of the common code form.
 */
@AdminTest
class ProjectAttributesPageTest {

    @Autowired
    private MockMvc mvc;

    @Autowired
    private JdbcClient jdbc;

    private String page(Browser browser, String path, String language) throws Exception {
        return browser.perform(browser.get(path).header(HttpHeaders.ACCEPT_LANGUAGE, language)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
    }

    private List<String> values(String project) {
        return jdbc.sql("SELECT attr_name || ':' || COALESCE(val_code, val_text) || ':' || main_flag FROM project_attr "
                + "WHERE project_id = :id ORDER BY attr_name, main_flag DESC, val_key").param("id", project)
                .query(String.class).list();
    }

    @Test
    @DisplayName("PAT-ADM-01: the definitions page lists the three system attributes with their labels, in Korean too, and the projects page links to it")
    void listsTheDefinitions() throws Exception {
        Browser browser = Browser.signedIn(mvc);
        String english = page(browser, "/project-attributes", "en");
        assertThat(english).contains("test_cases").contains("test_gate").contains(">kind<").contains("Test cases")
                .contains("id=\"modal-attr-def\"");
        assertThat(page(browser, "/project-attributes", "ko")).contains("테스트 케이스");
        assertThat(page(browser, "/projects", "en")).contains("href=\"/project-attributes\"");
    }

    @Test
    @DisplayName("PAT-ADM-02: the owner adds a text attribute on the page and it is stored with its labels; a name that is not in the format is refused with the name input marked and nothing stored")
    void addsADefinition() throws Exception {
        String name = "team_" + Long.toString(System.nanoTime(), 36).substring(0, 8);
        Browser browser = Browser.signedIn(mvc);
        browser.perform(browser.form("/project-attributes", Form.of("name", name, "type", "TEXT", "nameKo", "담당 팀",
                "nameEn", "Team", "sortOrder", "60", "state", "ACTIVE"), browser.csrfOf("/project-attributes")))
                .andExpect(redirectedUrl("/project-attributes"));
        assertThat(jdbc.sql("SELECT name_en FROM project_attr_def WHERE attr_name = :n").param("n", name).query(String.class)
                .single()).isEqualTo("Team");
        assertThat(page(browser, "/project-attributes", "en")).contains(name);

        String html = browser.perform(browser.form("/project-attributes", Form.of("name", "Bad Name", "type", "TEXT",
                "nameKo", "x"), browser.csrfOf("/project-attributes")).header(HttpHeaders.ACCEPT_LANGUAGE, "en"))
                .andExpect(status().isBadRequest()).andReturn().getResponse().getContentAsString();
        assertThat(html).contains("id=\"attr-def-name-error\"").contains("data-open-on-load=\"true\"");
        assertThat(jdbc.sql("SELECT COUNT(*) FROM project_attr_def WHERE attr_name = 'Bad Name'").query(Long.class).single())
                .isZero();
    }

    @Test
    @DisplayName("PAT-ADM-03: the add form of a project carries its kinds (the chosen main one first) and the test switch; the edit form replaces them; a kind that is no code is refused and the project is not added")
    void projectFormsCarryTheAttributes() throws Exception {
        String unique = Long.toString(System.nanoTime(), 36);
        String id = "pa" + unique;
        Browser browser = Browser.signedIn(mvc);
        MultiValueMap<String, String> add = Form.of("id", id, "code", "PA" + unique.toUpperCase(java.util.Locale.ROOT),
                "title", "Attributes", "attr_names", "kind", "attr_kind", "software", "attr_kind", "data",
                "attrmain_kind", "data", "attr_names", "test_cases", "attr_test_cases", "Y");
        browser.perform(browser.form("/projects", add, browser.csrfOf("/projects"))).andExpect(redirectedUrl("/projects"));
        assertThat(values(id)).containsExactly("kind:data:1", "kind:software:0", "test_cases:Y:0");

        long version = jdbc.sql("SELECT version FROM project WHERE id = :id").param("id", id).query(Long.class).single();
        browser.perform(browser.form("/projects/edit", Form.of("id", id, "displayName", "Attributes", "title", "Attributes", "version",
                Long.toString(version), "attr_names", "kind", "attr_kind", "research", "attr_names", "test_cases",
                "attr_test_cases", "N"), browser.csrfOf("/projects"))).andExpect(redirectedUrl("/projects"));
        assertThat(values(id)).containsExactly("kind:research:1", "test_cases:N:0");

        String other = "pb" + unique;
        browser.perform(browser.form("/projects", Form.of("id", other, "code", "PB" + unique.toUpperCase(java.util.Locale.ROOT),
                "title", "Attributes", "attr_names", "kind", "attr_kind", "no_such_kind"), browser.csrfOf("/projects")))
                .andExpect(status().isBadRequest());
        assertThat(jdbc.sql("SELECT COUNT(*) FROM project WHERE id = :id").param("id", other).query(Long.class).single())
                .isZero();
    }

    @Test
    @DisplayName("PAT-ADM-04: the code form shows ten attribute inputs and stores the columns it is sent (atrb01 of a project kind is Y or N); a form without them keeps the values")
    void codeFormCarriesTheAttributeColumns() throws Exception {
        String code = "k" + Long.toString(System.nanoTime(), 36);
        Browser browser = Browser.signedIn(mvc);
        String html = page(browser, "/codes", "en");
        assertThat(html).contains("id=\"atrb-1\"").contains("id=\"atrb-10\"").contains("id=\"code-attributes-field\"");

        MultiValueMap<String, String> fields = Form.of("group", "PROJECT_KIND", "code", code, "nameKo", "종류", "sortOrder", "80");
        fields.add("atrb", "Y");
        fields.add("atrb", "note");
        for (int i = 3; i <= 10; i++) {
            fields.add("atrb", "");
        }
        browser.perform(browser.form("/codes", fields, browser.csrfOf("/codes"))).andExpect(redirectedUrl("/codes"));
        String query = "SELECT atrb01 || '/' || atrb02 FROM common_code WHERE code_group = 'PROJECT_KIND' AND code = :c";
        assertThat(jdbc.sql(query).param("c", code).query(String.class).single()).isEqualTo("Y/note");

        browser.perform(browser.form("/codes", Form.of("group", "PROJECT_KIND", "code", code, "nameKo", "종류 2",
                "sortOrder", "80"), browser.csrfOf("/codes"))).andExpect(redirectedUrl("/codes"));
        assertThat(jdbc.sql(query).param("c", code).query(String.class).single()).isEqualTo("Y/note");

        MultiValueMap<String, String> wrong = Form.of("group", "PROJECT_KIND", "code", code, "nameKo", "종류", "atrb", "maybe");
        browser.perform(browser.form("/codes", wrong, browser.csrfOf("/codes"))).andExpect(status().isBadRequest());
        assertThat(jdbc.sql(query).param("c", code).query(String.class).single()).isEqualTo("Y/note");
    }
}
