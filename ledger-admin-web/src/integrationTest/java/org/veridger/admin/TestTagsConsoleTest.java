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
import java.util.regex.MatchResult;
import java.util.regex.Pattern;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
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

/** The tags of the test cases at the console: their list and its forms, and the tags to choose on the form of a case. */
@VeridgerKind("INT")
@AdminTest
class TestTagsConsoleTest {

    private static final String TAGS = "/tests/tags";

    @Autowired
    private MockMvc mvc;
    @Autowired
    private Seeds seeds;
    @Autowired
    private ProjectAttributeService attributes;
    @Autowired
    private TestTagRepository tags;

    private String testsProject() {
        Seeded project = seeds.project();
        attributes.set(project.project(), List.of(new ProjectAttrInput("test_cases", List.of("Y"), null)), null,
                TestOwners.OWNER);
        return project.project();
    }

    private void tag(String project, String name, TestTagState state) {
        tags.insert(new TestTagRepository.Tag(project, name.toUpperCase(Locale.ROOT), name, state, 0, "user:owner",
                Instant.parse("2026-12-23T00:00:00Z")));
    }

    private static String page(Browser owner, String address, String language) throws Exception {
        return owner.perform(owner.get(address).header(HttpHeaders.ACCEPT_LANGUAGE, language)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
    }

    private static MultiValueMap<String, String> change(String project, String code, String field, String value, long version) {
        return Form.of("project", project, "code", code, field, value, "expectedVersion", Long.toString(version),
                "operationKey", UUID.randomUUID().toString(), "returnTo", TAGS + "?project=" + project + "&limit=50");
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
    @DisplayName("an empty list opens the form to add a tag; a tag is added, renamed, retired and used again, and each result is told in the language of the page")
    void theOwnerKeepsTheTags() throws Exception {
        String project = testsProject();
        String list = TAGS + "?project=" + project;
        String shown = TAGS + "?project=" + project + "&limit=50";
        Browser owner = Browser.signedIn(mvc);

        assertThat(page(owner, list, "en")).contains("This project has no tags yet", "<details class=\"milestone-add-details\" open");
        assertThat(page(owner, list, "ko")).contains("아직 태그가 없습니다", "태그 추가");
        String csrf = owner.csrfOf(list);

        owner.perform(owner.form(TAGS, Form.of("project", project, "code", "SMOKE", "name", " 연기 시험 ",
                "operationKey", UUID.randomUUID().toString()), csrf)).andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl(shown));
        assertThat(page(owner, shown, "ko")).contains("태그 SMOKE을(를) 추가했습니다.", "연기 시험", "사용 중", ">사용 중지</button>")
                .doesNotContain("milestone-add-details\" open");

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
        String csrf = owner.csrfOf(TAGS + "?project=" + project);

        record Refusal(String code, String name, int status, String marked, String sentence) {
        }
        for (Refusal bad : List.of(
                new Refusal("SMOKE", "another", 409, "tag-code", "already has a tag with this code"),
                new Refusal("OTHER", "smoke", 409, "tag-name", "already has a tag with this name"),
                new Refusal("other", "another", 400, "tag-code", "must be uppercase letters, digits, or underscores"),
                new Refusal("OTHER", " ", 400, "tag-name", "Enter a value."))) {
            String html = refused(owner, TAGS, Form.of("project", project, "code", bad.code(), "name", bad.name(),
                    "operationKey", UUID.randomUUID().toString()), csrf, bad.status());
            assertThat(html).as(bad.toString()).contains("milestone-add-details\" open", "value=\"" + bad.code() + "\"")
                    .containsPattern("id=\"" + bad.marked() + "\"[^>]*aria-invalid=\"true\"")
                    .containsPattern("id=\"" + bad.marked() + "-error\"[^>]*>[^<]*" + Pattern.quote(bad.sentence()));
            assertThat(Pattern.compile("aria-invalid=\"true\"").matcher(html).results().count()).as(bad.toString()).isOne();
        }

        String taken = refused(owner, TAGS + "/rename", change(project, "SLOW", "name", "smoke", 0), csrf, 409);
        assertThat(taken).contains("already has a tag with this name").containsPattern("<details open=\"open\">\\s*<summary><span>Rename")
                .containsPattern("value=\"smoke\"[^>]*aria-invalid=\"true\"");

        tags.update(new TestTagRepository.Tag(project, "SLOW", "slower", TestTagState.ACTIVE, 1, "user:owner",
                Instant.parse("2026-12-23T00:00:00Z")), 0);
        String conflict = refused(owner, TAGS + "/rename", change(project, "SLOW", "name", "slowest", 0), csrf, 409);
        assertThat(conflict).contains("Could not save the form", "value=\"slowest\"", ">slower</strong>")
                .containsPattern("name=\"expectedVersion\" value=\"1\"").doesNotContain("aria-invalid=\"true\"");
        assertThat(refused(owner, TAGS + "/state", change(project, "SLOW", "state", "GONE", 1), csrf, 400))
                .contains("Could not save the form");
        assertThat(tags.find(project, "SLOW").orElseThrow().name()).isEqualTo("slower");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9780")
    @Test
    @DisplayName("the tags are listed by code in pages, and a change made on a later page comes back to that page")
    void pages() throws Exception {
        String project = testsProject();
        for (int number = 10; number < 14; number++) {
            tag(project, "t" + number, TestTagState.ACTIVE);
        }
        Browser owner = Browser.signedIn(mvc);
        String first = page(owner, TAGS + "?project=" + project + "&limit=3", "en");
        assertThat(first).contains(">T10</span>", ">T12</span>").doesNotContain(">T13</span>");
        String next = Pattern.compile("href=\"([^\"]+)\" rel=\"next\"").matcher(first).results().findFirst()
                .map(MatchResult::group).orElseThrow();
        String second = next.substring(next.indexOf('"') + 1, next.indexOf("\" rel")).replace("&amp;", "&");
        assertThat(page(owner, second, "en")).contains(">T13</span>").doesNotContain(">T12</span>");

        MultiValueMap<String, String> form = change(project, "T13", "state", "RETIRED", 0);
        form.set("returnTo", second);
        String back = Objects.requireNonNull(owner.perform(owner.form(TAGS + "/state", form,
                owner.csrfOf(TAGS + "?project=" + project))).andExpect(status().is3xxRedirection()).andReturn().getResponse()
                .getRedirectedUrl());
        assertThat(back).isEqualTo(second);
        assertThat(page(owner, back, "en")).contains("Tag T13 retired.", ">T13</span>");

        form = change(project, "T13", "state", "ACTIVE", 1);
        form.set("returnTo", "https://example.invalid/tests/tags?project=" + project);
        owner.perform(owner.form(TAGS + "/state", form, owner.csrfOf(TAGS + "?project=" + project)))
                .andExpect(redirectedUrl(TAGS + "?project=" + project + "&limit=50"));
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
        tags.update(new TestTagRepository.Tag(project, "SMOKE", "smoke", TestTagState.RETIRED, 1, "user:owner",
                Instant.parse("2026-12-23T00:00:00Z")), 0);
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
