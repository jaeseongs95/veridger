// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.util.MultiValueMap;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.admin.support.AdminTest;
import org.veridger.admin.support.Browser;
import org.veridger.admin.support.Browser.Form;
import org.veridger.admin.support.Seeds;
import org.veridger.admin.support.Seeds.Seeded;
import org.veridger.application.admin.ProjectAttributeService;
import org.veridger.database.repository.TestTagRepository;
import org.veridger.domain.model.ProjectAttrInput;
import org.veridger.domain.rule.TestTagState;
import org.veridger.testing.TestOwners;
import org.veridger.testplatform.database.TestSql;

/** The tags of the test cases at the console: their list and its forms, and the tags to choose on the form of a case. */
@VeridgerKind("INT")
@AdminTest
@RequiredArgsConstructor
class TestTagsConsoleTest {

    private static final String TAGS = "/tests/tags";
    private static final String CASES = "/tests";
    private static final String OPEN = "id=\"modal-test-tags\"[^>]*data-open-on-load=\"true\"";

    private final MockMvc mvc;
    private final Seeds seeds;
    private final ProjectAttributeService attributes;
    private final TestTagRepository tags;
    private final TestSql jdbc;

    private String testsProject() {
        Seeded project = seeds.project();
        attributes.set(project.project(), List.of(new ProjectAttrInput("test_cases", List.of("Y"), null)), null,
                TestOwners.OWNER);
        return project.project();
    }

    private void tag(String project, String name, TestTagState state) {
        jdbc.inTransaction(() -> tags.insert(new TestTagRepository.Tag(project, name.toUpperCase(Locale.ROOT), name, state, 0, "user:owner",
                Instant.parse("2026-12-23T00:00:00Z"))));
    }

    private static String page(Browser owner, String address, String language) throws Exception {
        return owner.perform(owner.get(address).header(HttpHeaders.ACCEPT_LANGUAGE, language)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
    }

    private static MultiValueMap<String, String> change(String project, String code, String field, String value, long version) {
        return Form.of("project", project, "code", code, field, value, "expectedVersion", Long.toString(version),
                "operationKey", UUID.randomUUID().toString(), "returnTo", CASES + "?project=" + project + "&limit=50");
    }

    /** Sends a form that is refused; answers the page that shows it again. */
    private static String refused(Browser owner, String address, MultiValueMap<String, String> form, String csrf, int status)
            throws Exception {
        return owner.perform(owner.form(address, form, csrf)).andExpect(status().is(status)).andReturn().getResponse()
                .getContentAsString();
    }

    /** The codes of the tags that a page offers for a case, in order; those that are checked end with a star. */
    private static List<String> offered(String html) {
        return Pattern.compile("name=\"tags\" value=\"([^\"]+)\"( checked=\"checked\")?").matcher(html).results()
                .map(found -> found.group(1) + (found.group(2) == null ? "" : "*")).toList();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9778")
    @Test
    @DisplayName("in the dialog of the case list a tag is added, renamed, retired and used again, and each result is told in the language of the page")
    void theOwnerKeepsTheTags() throws Exception {
        String project = testsProject();
        String list = CASES + "?project=" + project;
        String shown = CASES + "?project=" + project + "&manageTags=true&limit=50";
        Browser owner = Browser.signedIn(mvc);

        assertThat(page(owner, list, "en")).contains("This project has no tags yet", "id=\"modal-test-tags\"")
                .doesNotContainPattern(OPEN);
        assertThat(page(owner, list, "ko")).contains("아직 태그가 없습니다", "태그 추가");
        String csrf = owner.csrfOf(list);

        owner.perform(owner.form(TAGS, Form.of("project", project, "code", "SMOKE", "name", " 연기 시험 ",
                "operationKey", UUID.randomUUID().toString()), csrf)).andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl(shown));
        assertThat(page(owner, shown, "ko")).contains("태그 SMOKE을(를) 추가했습니다.", "연기 시험", "사용 중", ">사용 중지</button>")
                .containsPattern(OPEN);

        owner.perform(owner.form(TAGS + "/rename", change(project, "SMOKE", "name", "smoke", 0), csrf))
                .andExpect(redirectedUrl(shown));
        assertThat(page(owner, shown, "en")).contains("Tag SMOKE renamed.", ">smoke</strong>").doesNotContain("연기 시험");

        owner.perform(owner.form(TAGS + "/state", change(project, "SMOKE", "state", "RETIRED", 1), csrf))
                .andExpect(redirectedUrl(shown));
        assertThat(page(owner, shown, "en")).contains("Tag SMOKE retired.", ">Retired</span>", "aria-label=\"Use again: smoke\"");

        owner.perform(owner.form(TAGS + "/state", change(project, "SMOKE", "state", "ACTIVE", 2), csrf))
                .andExpect(redirectedUrl(shown));
        assertThat(page(owner, shown, "ko")).contains("태그 SMOKE을(를) 다시 사용합니다.", "aria-label=\"사용 중지: smoke\"");
        assertThat(tags.find(project, "SMOKE").orElseThrow().version()).isEqualTo(3);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9779")
    @Test
    @DisplayName("a refused form keeps what was typed and marks the input that is wrong: a code or a name that is taken, a code of another form, a missing name, and a tag that was changed meanwhile")
    void refusedForms() throws Exception {
        String project = testsProject();
        tag(project, "smoke", TestTagState.ACTIVE);
        tag(project, "slow", TestTagState.ACTIVE);
        Browser owner = Browser.signedIn(mvc);
        String csrf = owner.csrfOf(CASES + "?project=" + project);

        record Refusal(String code, String name, int status, String marked, String sentence) {
        }
        for (Refusal bad : List.of(
                new Refusal("SMOKE", "another", 409, "tag-code", "already has a tag with this code"),
                new Refusal("OTHER", "smoke", 409, "tag-name", "already has a tag with this name"),
                new Refusal("other", "another", 400, "tag-code", "must be uppercase letters, digits, or underscores"),
                new Refusal("OTHER", " ", 400, "tag-name", "Enter a value."))) {
            String html = refused(owner, TAGS, Form.of("project", project, "code", bad.code(), "name", bad.name(),
                    "operationKey", UUID.randomUUID().toString()), csrf, bad.status());
            assertThat(html).as(bad.toString()).containsPattern(OPEN).contains("value=\"" + bad.code() + "\"")
                    .containsPattern("id=\"" + bad.marked() + "\"[^>]*aria-invalid=\"true\"")
                    .containsPattern("id=\"" + bad.marked() + "-error\"[^>]*>[^<]*" + Pattern.quote(bad.sentence()));
            assertThat(Pattern.compile("aria-invalid=\"true\"").matcher(html).results().count()).as(bad.toString()).isOne();
        }

        String taken = refused(owner, TAGS + "/rename", change(project, "SLOW", "name", "smoke", 0), csrf, 409);
        assertThat(taken).containsPattern(OPEN).contains("already has a tag with this name").containsPattern("<details open=\"open\">\\s*<summary><span>Rename")
                .containsPattern("value=\"smoke\"[^>]*aria-invalid=\"true\"");

        jdbc.inTransaction(() -> tags.update(new TestTagRepository.Tag(project, "SLOW", "slower", TestTagState.ACTIVE, 1, "user:owner",
                Instant.parse("2026-12-23T00:00:00Z")), 0));
        String conflict = refused(owner, TAGS + "/rename", change(project, "SLOW", "name", "slowest", 0), csrf, 409);
        assertThat(conflict).contains("Could not save the form", "value=\"slowest\"", ">slower</strong>")
                .containsPattern("name=\"expectedVersion\" value=\"1\"").doesNotContain("aria-invalid=\"true\"");
        assertThat(refused(owner, TAGS + "/state", change(project, "SLOW", "state", "GONE", 1), csrf, 400))
                .contains("Could not save the form");
        assertThat(tags.find(project, "SLOW").orElseThrow().name()).isEqualTo("slower");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9780")
    @Test
    @DisplayName("a change of a tag comes back to the page of the case list it was made from, with its filters; an address of another place is not followed")
    void aChangeComesBackToTheList() throws Exception {
        String project = testsProject();
        tag(project, "slow", TestTagState.ACTIVE);
        Browser owner = Browser.signedIn(mvc);
        String filters = "?project=" + project + "&kind=MANUAL&state=ACTIVE&priority=P1&tag=SLOW&withoutTest=true&q=text";
        String html = page(owner, CASES + filters + "&limit=25", "en");
        assertThat(html).contains("name=\"returnTo\" value=\"" + (CASES + filters + "&limit=25").replace("&", "&amp;") + "\"");

        MultiValueMap<String, String> form = change(project, "SLOW", "state", "RETIRED", 0);
        form.set("returnTo", CASES + filters + "&limit=25");
        String csrf = owner.csrfOf(CASES + "?project=" + project);
        owner.perform(owner.form(TAGS + "/state", form, csrf))
                .andExpect(redirectedUrl(CASES + filters + "&manageTags=true&limit=25"));

        form = change(project, "SLOW", "state", "ACTIVE", 1);
        form.set("returnTo", "https://example.invalid/tests?project=" + project);
        owner.perform(owner.form(TAGS + "/state", form, csrf))
                .andExpect(redirectedUrl(CASES + "?project=" + project + "&manageTags=true&limit=50"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10064")
    @Test
    @DisplayName("the case list is narrowed by a tag that is chosen, a retired one too, and the next page keeps the tag")
    void theListIsNarrowedByATag() throws Exception {
        String project = testsProject();
        tag(project, "smoke", TestTagState.RETIRED);
        tag(project, "slow", TestTagState.ACTIVE);
        Browser owner = Browser.signedIn(mvc);
        String csrf = owner.csrfOf("/tests/new?project=" + project);
        for (String title : List.of("First tagged", "Second tagged", "Without a tag")) {
            String url = Objects.requireNonNull(owner.perform(owner.form(CASES, Form.of("project", project, "kind", "MANUAL",
                    "title", title, "purpose", "Is found by its tag", "operationKey", UUID.randomUUID().toString()), csrf))
                    .andExpect(status().is3xxRedirection()).andReturn().getResponse().getRedirectedUrl());
            if (!title.startsWith("Without")) {
                jdbc.inTransaction(() -> tags.attach(List.of(new TestTagRepository.CaseTag(project, url.substring("/tests/".length()), "SMOKE"))));
            }
        }

        String first = page(owner, CASES + "?project=" + project + "&tag=SMOKE&limit=1", "en");
        assertThat(first).contains("First tagged", "Reset filters")
                .containsPattern("<option value=\"SMOKE\"\\s+selected=\"selected\">smoke \\(Retired\\)</option>")
                .doesNotContain("Second tagged", "Without a tag");
        String next = Pattern.compile("href=\"([^\"]+)\" rel=\"next\"").matcher(first).results().findFirst()
                .map(found -> found.group(1)).orElseThrow().replace("&amp;", "&");
        assertThat(page(owner, next, "en")).contains("Second tagged").doesNotContain("First tagged", "Without a tag");
        assertThat(page(owner, CASES + "?project=" + project + "&tag=SLOW", "en"))
                .doesNotContain("First tagged", "Second tagged", "Without a tag");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9781")
    @Test
    @DisplayName("the form of a case offers the active tags of its project and the retired ones that the case has, the chosen ones first; a tag that was retired meanwhile is refused on the tags")
    void theTagsOfACaseAreChosen() throws Exception {
        String project = testsProject();
        Browser owner = Browser.signedIn(mvc);
        String newCase = "/tests/new?project=" + project;
        assertThat(page(owner, newCase, "en")).contains("This project has no active tag to choose.", "Manage tags");
        tag(project, "auth", TestTagState.ACTIVE);
        tag(project, "slow", TestTagState.ACTIVE);
        tag(project, "smoke", TestTagState.ACTIVE);
        tag(project, "zeta", TestTagState.RETIRED);
        assertThat(offered(page(owner, newCase, "en"))).containsExactly("AUTH", "SLOW", "SMOKE");
        String csrf = owner.csrfOf(newCase);

        String caseUrl = Objects.requireNonNull(owner.perform(owner.form("/tests", Form.of("project", project, "kind",
                "MANUAL", "title", "Tagged case", "purpose", "Has two tags", "tags", "SLOW", "tags", "SMOKE",
                "operationKey", UUID.randomUUID().toString()), csrf)).andExpect(status().is3xxRedirection()).andReturn()
                .getResponse().getRedirectedUrl());
        String caseId = caseUrl.substring("/tests/".length());
        jdbc.inTransaction(() -> tags.update(new TestTagRepository.Tag(project, "SMOKE", "smoke", TestTagState.RETIRED, 1, "user:owner",
                Instant.parse("2026-12-23T00:00:00Z")), 0));
        assertThat(offered(page(owner, caseUrl, "en"))).containsExactly("SLOW*", "SMOKE*", "AUTH");

        MultiValueMap<String, String> edit = Form.of("projectId", project, "expectedVersion", "0", "title", "Tagged case",
                "purpose", "Has two tags", "state", "ACTIVE", "tags", "AUTH", "tags", "ZETA",
                "operationKey", UUID.randomUUID().toString());
        String refused = refused(owner, caseUrl + "/edit", edit, csrf, 400);
        assertThat(refused).contains("A tag that was chosen is no longer active").containsPattern("<fieldset[^>]*aria-invalid=\"true\"");
        assertThat(offered(refused)).containsExactly("AUTH*", "SLOW", "SMOKE");

        edit.put("tags", List.of("SMOKE"));
        owner.perform(owner.form(caseUrl + "/edit", edit, csrf)).andExpect(redirectedUrl(caseUrl));
        assertThat(tags.tagsOfCases(project, List.of(caseId)).get(caseId)).extracting(TestTagRepository.Tag::code)
                .containsExactly("SMOKE");
        edit.remove("tags");
        edit.set("expectedVersion", "1");
        edit.set("operationKey", UUID.randomUUID().toString());
        owner.perform(owner.form(caseUrl + "/edit", edit, csrf)).andExpect(redirectedUrl(caseUrl));
        assertThat(tags.tagsOfCases(project, List.of(caseId))).isEmpty();
    }
}
