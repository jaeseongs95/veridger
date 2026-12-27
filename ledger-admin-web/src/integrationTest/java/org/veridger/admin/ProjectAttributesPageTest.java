// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.Locale;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.admin.support.AdminTest;
import org.veridger.admin.support.Browser;
import org.veridger.admin.support.Browser.Form;
import org.veridger.admin.support.RefusedInput;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultMatcher;
import org.springframework.util.MultiValueMap;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.testplatform.database.TestSql;

/**
 * The project attributes on the console: the page of the definitions ({@code /project-attributes}), the attribute inputs of the
 * project forms and the attribute columns of the common code form.
 */
@VeridgerKind("INT")
@AdminTest
@RequiredArgsConstructor
class ProjectAttributesPageTest {

    private final MockMvc mvc;

    private final TestSql jdbc;

    private String page(Browser browser, String path, String language) throws Exception {
        return browser.perform(browser.get(path).header(HttpHeaders.ACCEPT_LANGUAGE, language)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
    }

    private List<@Nullable String> values(String project) {
        return jdbc.sql("SELECT attr_name || ':' || COALESCE(val_code, val_text) || ':' || main_flag FROM project_attr "
                + "WHERE project_id = :id ORDER BY attr_name, main_flag DESC, val_key").param("id", project)
                .query(String.class).list();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7833")
    @Test
    @DisplayName("PAT-ADM-01: the definitions page lists the system attributes directly at /project-attributes, in Korean too, while /projects hides the management button")
    void listsTheDefinitions() throws Exception {
        Browser browser = Browser.signedIn(mvc);
        String english = page(browser, "/project-attributes", "en");
        assertThat(english).contains("test_cases").contains("test_gate").contains(">kind<").contains("Test cases")
                .contains("id=\"modal-attr-def\"");
        assertThat(page(browser, "/project-attributes", "ko")).contains("테스트 케이스");
        assertThat(page(browser, "/projects", "en")).doesNotContain("href=\"/project-attributes\"");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7834")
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

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7835")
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

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7836")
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
                "sortOrder", "80", "version", codeVersion(code)), browser.csrfOf("/codes"))).andExpect(redirectedUrl("/codes"));
        assertThat(jdbc.sql(query).param("c", code).query(String.class).single()).isEqualTo("Y/note");

        MultiValueMap<String, String> wrong = Form.of("group", "PROJECT_KIND", "code", code, "nameKo", "종류", "atrb", "maybe",
                "version", codeVersion(code));
        browser.perform(browser.form("/codes", wrong, browser.csrfOf("/codes"))).andExpect(status().isBadRequest());
        assertThat(jdbc.sql(query).param("c", code).query(String.class).single()).isEqualTo("Y/note");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7837")
    @Test
    @DisplayName("Project add and edit modals localize attribute labels and code options according to Accept-Language without leaking Korean into English")
    void projectModalsLocalizeAttributeLabelsAndCodeOptions() throws Exception {
        Browser browser = Browser.signedIn(mvc);

        String english = page(browser, "/projects", "en");
        String addEn = dialogFrom(english, "id=\"modal-project-add\"");
        String editEn = dialogFrom(english, "id=\"modal-project-edit\"");
        for (String modal : List.of(addEn, editEn)) {
            assertThat(modal)
                    .contains(">Kind<", ">Software<", ">Data<", ">Research<", ">Test cases<", ">Test gate<",
                            ">Rules enforcement<")
                    .doesNotContain("구분", "소프트웨어", "테스트 케이스", "테스트 게이트", "규칙 집행");
        }

        String korean = page(browser, "/projects", "ko");
        String addKo = dialogFrom(korean, "id=\"modal-project-add\"");
        String editKo = dialogFrom(korean, "id=\"modal-project-edit\"");
        for (String modal : List.of(addKo, editKo)) {
            assertThat(modal)
                    .contains(">구분<", ">소프트웨어<", ">테스트 케이스 사용<", ">테스트 완료 차단<", ">규칙 집행<");
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7838")
    @Test
    @DisplayName("/codes displays affected project count for operational groups, rejects unconfirmed operational attribute edits, allows non-operational edits, and saves with confirmation")
    void operationalCodeAttributeChangeShowsImpactAndRequiresConfirmation() throws Exception {
        String unique = Long.toString(System.nanoTime(), 36);
        String code = "opk" + unique;
        Browser browser = Browser.signedIn(mvc);

        // Create a PROJECT_KIND code with atrb01=Y and atrb02=init
        MultiValueMap<String, String> create = Form.of("group", "PROJECT_KIND", "code", code, "nameKo", "운영분류",
                "nameEn", "Op Kind", "sortOrder", "85");
        create.add("atrb", "Y");
        create.add("atrb", "init");
        browser.perform(browser.form("/codes", create, browser.csrfOf("/codes")))
                .andExpect(redirectedUrl("/codes"));

        // Create two projects using this kind
        for (int i = 1; i <= 2; i++) {
            String pid = "op" + i + unique;
            String pcode = ("OP" + i + unique).toUpperCase(Locale.ROOT);
            browser.perform(browser.form("/projects", Form.of("id", pid, "code", pcode, "title", "Op Project " + i,
                    "attr_names", "kind", "attr_kind", code), browser.csrfOf("/projects")))
                    .andExpect(redirectedUrl("/projects"));
        }

        // GET /codes renders affected project count in EN and KO and attaches data-affected-projects
        String enCodes = page(browser, "/codes", "en");
        String enRow = rowOf(enCodes, code);
        assertThat(enRow).contains("Affected projects: 2").contains("data-affected-projects=\"2\"");
        assertThat(enCodes).contains("data-operational-slots=").contains("PROJECT_KIND").contains("atrb01");

        String koCodes = page(browser, "/codes", "ko");
        assertThat(rowOf(koCodes, code)).contains("영향 프로젝트: 2개");

        String attrQuery = "SELECT atrb01 || '/' || atrb02 FROM common_code WHERE code_group = 'PROJECT_KIND' AND code = :c";

        // Unconfirmed change to atrb01 is rejected (JSON + HTML in EN and KO) without mutating DB
        MultiValueMap<String, String> unconfirmed = Form.of("group", "PROJECT_KIND", "code", code, "nameKo", "운영분류",
                "nameEn", "Op Kind", "sortOrder", "85",
                "version", codeVersion(code));
        unconfirmed.add("atrb", "N");
        unconfirmed.add("atrb", "init");
        browser.perform(browser.form("/codes", unconfirmed, browser.csrfOf("/codes"))
                        .accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.errors[0].path").value("confirm_impact"))
                .andExpect(jsonPath("$.details.affectedProjects[0]").value("2"));
        assertThat(jdbc.sql(attrQuery).param("c", code).query(String.class).single()).isEqualTo("Y/init");

        String recoveryEn = browser.perform(browser.form("/codes", unconfirmed, browser.csrfOf("/codes"))
                        .header(HttpHeaders.ACCEPT_LANGUAGE, "en"))
                .andExpect(status().isBadRequest()).andReturn().getResponse().getContentAsString();
        assertThat(recoveryEn)
                .contains("data-open-on-load=\"true\"")
                .contains("id=\"confirm-impact-error\"")
                .contains("2");

        String recoveryKo = browser.perform(browser.form("/codes", unconfirmed, browser.csrfOf("/codes"))
                        .header(HttpHeaders.ACCEPT_LANGUAGE, "ko"))
                .andExpect(status().isBadRequest()).andReturn().getResponse().getContentAsString();
        assertThat(recoveryKo).contains("id=\"confirm-impact-error\"").contains("2");

        // Blank confirmImpact parameter must also be rejected
        MultiValueMap<String, String> blankConfirm = Form.of("group", "PROJECT_KIND", "code", code, "nameKo", "운영분류",
                "nameEn", "Op Kind", "sortOrder", "85", "confirmImpact", "   ",
                "version", codeVersion(code));
        blankConfirm.add("atrb", "N");
        blankConfirm.add("atrb", "init");
        browser.perform(browser.form("/codes", blankConfirm, browser.csrfOf("/codes"))
                        .accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].path").value("confirm_impact"));
        assertThat(jdbc.sql(attrQuery).param("c", code).query(String.class).single()).isEqualTo("Y/init");

        // Changing non-operational fields (nameEn + atrb02) without confirmImpact is allowed
        MultiValueMap<String, String> nonOperational = Form.of("group", "PROJECT_KIND", "code", code, "nameKo", "운영분류",
                "nameEn", "Op Kind Renamed", "sortOrder", "85",
                "version", codeVersion(code));
        nonOperational.add("atrb", "Y");
        nonOperational.add("atrb", "note-updated");
        browser.perform(browser.form("/codes", nonOperational, browser.csrfOf("/codes")))
                .andExpect(redirectedUrl("/codes"));
        assertThat(jdbc.sql(attrQuery).param("c", code).query(String.class).single()).isEqualTo("Y/note-updated");

        // Confirmed change to atrb01 succeeds, updates DB, and records CODE_SET audit with affected_projects=2
        MultiValueMap<String, String> confirmed = Form.of("group", "PROJECT_KIND", "code", code, "nameKo", "운영분류",
                "nameEn", "Op Kind Renamed", "sortOrder", "85", "confirmImpact", "yes",
                "version", codeVersion(code));
        confirmed.add("atrb", "N");
        confirmed.add("atrb", "note-updated");
        browser.perform(browser.form("/codes", confirmed, browser.csrfOf("/codes")))
                .andExpect(redirectedUrl("/codes"));
        assertThat(jdbc.sql(attrQuery).param("c", code).query(String.class).single()).isEqualTo("N/note-updated");
        String auditDetail = jdbc.sql(
                "SELECT detail FROM owner_audit WHERE operation = 'CODE_SET' AND subject = :s ORDER BY id DESC LIMIT 1")
                .param("s", "PROJECT_KIND/" + code).query(String.class).single();
        assertThat(auditDetail).contains("attributes=atrb01").contains("affected_projects=2");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9764")
    @Test
    @DisplayName("a refused edit of a system attribute opens its editor again marked as the edit of a system attribute; a "
            + "refused new attribute is marked as new, also when it has the name of a system attribute")
    void aRefusedEditOfASystemAttributeIsMarked() throws Exception {
        Browser browser = Browser.signedIn(mvc);
        String edited = refusedDefinition(browser, Form.of("name", "kind", "type", "CODE", "codeGroup", "PROJECT_KIND",
                "nameKo", "   ", "version", versionOf("kind")), status().isBadRequest());
        assertThat(edited).contains("data-open-on-load=\"true\"", "data-attr-def-action=\"edit\"", "data-attr-def-system");

        String added = refusedDefinition(browser, Form.of("name", "kind", "type", "TEXT", "nameKo", "   "),
                status().is4xxClientError());
        assertThat(added).contains("data-open-on-load=\"true\"", "data-attr-def-action=\"add\"")
                .doesNotContain("data-attr-def-system");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9765")
    @Test
    @DisplayName("an attribute added under a name that is taken is refused: the add form opens again with what was typed and "
            + "tells that the name exists, and the attribute that has the name stays as it is")
    void aTakenNameIsNotAddedAgain() throws Exception {
        String name = "area_" + Long.toString(System.nanoTime(), 36).substring(0, 8);
        Browser browser = Browser.signedIn(mvc);
        browser.perform(browser.form("/project-attributes", Form.of("name", name, "type", "TEXT", "nameKo", "영역",
                "nameEn", "Area", "defaultValue", "none"), browser.csrfOf("/project-attributes")))
                .andExpect(redirectedUrl("/project-attributes"));
        String version = versionOf(name);

        String refused = refusedDefinition(browser, Form.of("name", name, "type", "TEXT", "nameKo", "구역", "nameEn", "Zone",
                "defaultValue", "east"), status().isConflict());

        assertThat(refused).contains("data-open-on-load=\"true\"", "data-attr-def-action=\"add\"",
                "value=\"" + name + "\"", "value=\"구역\"", "value=\"Zone\"", "value=\"east\"",
                "The same name, code or ID exists already, so nothing was saved. Enter another one.")
                .doesNotContain(name + " already exists.");
        assertThat(RefusedInput.of(refused)).extracting(RefusedInput::id).containsExactly("attr-def-name");
        assertThat(textsOf(name)).isEqualTo("영역/Area/none");
        assertThat(versionOf(name)).isEqualTo(version);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9766")
    @Test
    @DisplayName("an edit takes a text the owner emptied: the required Korean name is refused and nothing changes, the default "
            + "is cleared and the English name is the Korean one again; a text the form did not send is kept")
    void anEmptiedTextOfAnEditIsNotIgnored() throws Exception {
        String name = "note_" + Long.toString(System.nanoTime(), 36).substring(0, 8);
        Browser browser = Browser.signedIn(mvc);
        browser.perform(browser.form("/project-attributes", Form.of("name", name, "type", "TEXT", "nameKo", "메모",
                "nameEn", "Note", "defaultValue", "none"), browser.csrfOf("/project-attributes")))
                .andExpect(redirectedUrl("/project-attributes"));

        refusedDefinition(browser, Form.of("name", name, "nameKo", "", "nameEn", "Memo", "defaultValue", "", "version",
                versionOf(name)), status().isBadRequest());
        assertThat(textsOf(name)).isEqualTo("메모/Note/none");

        browser.perform(browser.form("/project-attributes", Form.of("name", name, "nameKo", "비고", "version", versionOf(name)),
                browser.csrfOf("/project-attributes"))).andExpect(redirectedUrl("/project-attributes"));
        assertThat(textsOf(name)).isEqualTo("비고/Note/none");

        browser.perform(browser.form("/project-attributes", Form.of("name", name, "nameKo", "비고", "nameEn", " ",
                "defaultValue", "", "version", versionOf(name)), browser.csrfOf("/project-attributes")))
                .andExpect(redirectedUrl("/project-attributes"));
        assertThat(textsOf(name)).isEqualTo("비고/비고/-");
    }

    /** The Korean name, the English name and the default of a stored definition ({@code -} for no default). */
    private String textsOf(String name) {
        return jdbc.sql("SELECT name_ko || '/' || name_en || '/' || COALESCE(default_val, '-') FROM project_attr_def "
                + "WHERE attr_name = :n").param("n", name).query(String.class).single();
    }

    /** The version of a stored definition, as the edit form of the page sends it. */
    private String versionOf(String name) {
        return jdbc.sql("SELECT version FROM project_attr_def WHERE attr_name = :n").param("n", name).query(Long.class)
                .single().toString();
    }

    /** The editor of the page that shows a refused definition again. */
    private static String refusedDefinition(Browser browser, MultiValueMap<String, String> form, ResultMatcher refusal)
            throws Exception {
        String html = browser.perform(browser.form("/project-attributes", form, browser.csrfOf("/project-attributes"))
                        .header(HttpHeaders.ACCEPT_LANGUAGE, "en"))
                .andExpect(refusal).andReturn().getResponse().getContentAsString();
        int start = html.indexOf("id=\"modal-attr-def\"");
        assertThat(start).as("the editor").isNotNegative();
        return html.substring(start, html.indexOf("</dialog>", start));
    }

    /** The part of {@code html} from {@code startMarker} to the end of its dialog. */
    private static String dialogFrom(String html, String startMarker) {
        String endMarker = "</dialog>";
        int start = html.indexOf(startMarker);
        assertThat(start).as("marker %s present", startMarker).isNotNegative();
        int end = html.indexOf(endMarker, start);
        assertThat(end).as("end marker %s after %s", endMarker, startMarker).isGreaterThan(start);
        return html.substring(start, end);
    }

    private static String rowOf(String html, String code) {
        int at = html.indexOf(">" + code + "<");
        assertThat(at).as("code %s present in table", code).isNotNegative();
        int start = html.lastIndexOf("<tr", at);
        int end = html.indexOf("</tr>", at);
        assertThat(start).isNotNegative();
        assertThat(end).isGreaterThan(start);
        return html.substring(start, end);
    }

    /** The version that the codes page carries for the project kind. */
    private String codeVersion(String code) {
        return jdbc.sql("SELECT version FROM common_code WHERE code_group = 'PROJECT_KIND' AND code = :c").param("c", code)
                .query(String.class).single();
    }
}
