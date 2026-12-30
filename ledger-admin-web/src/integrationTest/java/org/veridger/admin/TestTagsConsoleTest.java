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
import org.veridger.admin.support.Page;
import org.veridger.admin.support.Seeds;
import org.veridger.admin.support.Seeds.Seeded;
import org.veridger.application.admin.ProjectAttributeService;
import org.veridger.database.repository.TestTagRepository;
import org.veridger.domain.model.ProjectAttrInput;
import org.veridger.domain.rule.TestTagState;
import org.veridger.testing.TestOwners;
import org.veridger.testplatform.database.TestSql;

/** What the server tells the console about the tags of the test cases: their list and forms, and the tags of the form of a case. */
@VeridgerKind("INT")
@AdminTest
@RequiredArgsConstructor
class TestTagsConsoleTest {

    private static final String TAGS = "/tests/tags";
    private static final String CASES = "/tests";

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

    private static Page page(Browser owner, String address, String language) throws Exception {
        return Page.of(owner.perform(owner.get(address).header(HttpHeaders.ACCEPT_LANGUAGE, language)).andExpect(status().isOk()));
    }

    private static MultiValueMap<String, String> change(String project, String code, String field, String value, long version) {
        return Form.of("project", project, "code", code, field, value, "expectedVersion", Long.toString(version),
                "operationKey", UUID.randomUUID().toString(), "returnTo", CASES + "?project=" + project + "&limit=25");
    }

    /** Sends a form that is refused; answers the page that shows it again. */
    private static Page refused(Browser owner, String address, MultiValueMap<String, String> form, String csrf, int status)
            throws Exception {
        return Page.of(owner.perform(owner.form(address, form, csrf)).andExpect(status().is(status)));
    }

    /** The codes of the tags that a page offers for a case, in order; those that are chosen end with a star. */
    private static List<String> offered(Page page) {
        return page.at("/tagChoices").valueStream()
                .map(tag -> tag.at("/code").asString() + (tag.at("/chosen").asBoolean(false) ? "*" : "")).toList();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9778")
    @Test
    @DisplayName("a tag of the case list is added, renamed, retired and used again, and the page is told each result and keeps the dialog open")
    void theOwnerKeepsTheTags() throws Exception {
        String project = testsProject();
        String list = CASES + "?project=" + project;
        String shown = CASES + "?project=" + project + "&manageTags=true&limit=25";
        Browser owner = Browser.signedIn(mvc);

        Page empty = page(owner, list, "en");
        assertThat(empty.at("/tags").size()).isZero();
        assertThat(empty.flag("/tagsOpen")).isFalse();
        assertThat(page(owner, list, "ko").text("/app/locale")).isEqualTo("ko");
        String csrf = empty.csrf();

        owner.perform(owner.form(TAGS, Form.of("project", project, "code", "SMOKE", "name", " 연기 시험 ",
                "operationKey", UUID.randomUUID().toString()), csrf)).andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl(shown));
        Page added = page(owner, shown, "ko");
        assertThat(added.flash()).isEqualTo("tests.tags.created");
        assertThat(added.texts("/flashArgs", "")).containsExactly("SMOKE");
        assertThat(added.flag("/tagsOpen")).isTrue();
        assertThat(added.entry("/tags", "/code", "SMOKE").at("/name").asString()).isEqualTo("연기 시험");
        assertThat(added.entry("/tags", "/code", "SMOKE").at("/state").asString()).isEqualTo("ACTIVE");

        owner.perform(owner.form(TAGS + "/rename", change(project, "SMOKE", "name", "smoke", 0), csrf))
                .andExpect(redirectedUrl(shown));
        Page renamed = page(owner, shown, "en");
        assertThat(renamed.flash()).isEqualTo("tests.tags.renamed");
        assertThat(renamed.texts("/tags", "/name")).containsExactly("smoke");

        owner.perform(owner.form(TAGS + "/state", change(project, "SMOKE", "state", "RETIRED", 1), csrf))
                .andExpect(redirectedUrl(shown));
        Page retired = page(owner, shown, "en");
        assertThat(retired.flash()).isEqualTo("tests.tags.retired");
        assertThat(retired.entry("/tags", "/code", "SMOKE").at("/state").asString()).isEqualTo("RETIRED");

        owner.perform(owner.form(TAGS + "/state", change(project, "SMOKE", "state", "ACTIVE", 2), csrf))
                .andExpect(redirectedUrl(shown));
        Page restored = page(owner, shown, "ko");
        assertThat(restored.flash()).isEqualTo("tests.tags.restored");
        assertThat(restored.entry("/tags", "/code", "SMOKE").at("/state").asString()).isEqualTo("ACTIVE");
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

        record Refusal(String code, String name, int status, String marked, String sentence, boolean taken) {
        }
        for (Refusal bad : List.of(
                new Refusal("SMOKE", "another", 409, "code", "", true),
                new Refusal("OTHER", "smoke", 409, "name", "", true),
                new Refusal("other", "another", 400, "code", "must be uppercase letters, digits, or underscores", false),
                new Refusal("OTHER", " ", 400, "name", "Enter a value.", false))) {
            Page page = refused(owner, TAGS, Form.of("project", project, "code", bad.code(), "name", bad.name(),
                    "operationKey", UUID.randomUUID().toString()), csrf, bad.status());
            assertThat(page.flag("/dialogRefused")).as(bad.toString()).isTrue();
            assertThat(page.flag("/newTag/failed")).as(bad.toString()).isTrue();
            assertThat(page.text("/newTag/code")).as(bad.toString()).isEqualTo(bad.code());
            if (bad.taken()) {
                // the page tells the sentence of a taken value at the input it names
                assertThat(page.text("/formErrorCode")).as(bad.toString()).isEqualTo("DUPLICATE_KEY");
                assertThat(page.flag("/newTag/codeTaken")).as(bad.toString()).isEqualTo("code".equals(bad.marked()));
                assertThat(page.flag("/newTag/nameTaken")).as(bad.toString()).isEqualTo("name".equals(bad.marked()));
                assertThat(page.refusal()).as(bad.toString()).isNotBlank();
            } else {
                assertThat(page.fieldErrors()).as(bad.toString()).containsOnlyKeys(bad.marked());
                assertThat(page.fieldErrors().get(bad.marked())).as(bad.toString()).contains(bad.sentence());
            }
        }

        Page taken = refused(owner, TAGS + "/rename", change(project, "SLOW", "name", "smoke", 0), csrf, 409);
        assertThat(taken.flag("/dialogRefused")).isTrue();
        assertThat(taken.refusal()).isNotBlank();
        assertThat(taken.text("/formErrorCode")).isEqualTo("DUPLICATE_KEY");
        assertThat(taken.text("/renameTag/code")).isEqualTo("SLOW");
        assertThat(taken.text("/renameTag/name")).isEqualTo("smoke");
        assertThat(taken.flag("/renameTag/nameTaken")).isTrue();

        jdbc.inTransaction(() -> tags.update(new TestTagRepository.Tag(project, "SLOW", "slower", TestTagState.ACTIVE, 1, "user:owner",
                Instant.parse("2026-12-23T00:00:00Z")), 0));
        Page conflict = refused(owner, TAGS + "/rename", change(project, "SLOW", "name", "slowest", 0), csrf, 409);
        assertThat(conflict.refusal()).isNotBlank();
        assertThat(conflict.text("/renameTag/name")).isEqualTo("slowest");
        assertThat(conflict.entry("/tags", "/code", "SLOW").at("/name").asString()).isEqualTo("slower");
        assertThat(conflict.entry("/tags", "/code", "SLOW").at("/version").asInt()).isEqualTo(1);
        assertThat(conflict.flag("/renameTag/nameTaken")).isFalse();
        assertThat(conflict.fieldErrors()).isEmpty();
        assertThat(refused(owner, TAGS + "/state", change(project, "SLOW", "state", "GONE", 1), csrf, 400).refusal()).isNotBlank();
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
        assertThat(page(owner, CASES + filters + "&limit=25", "en").text("/listHref")).isEqualTo(CASES + filters + "&limit=25");

        MultiValueMap<String, String> form = change(project, "SLOW", "state", "RETIRED", 0);
        form.set("returnTo", CASES + filters + "&limit=25");
        String csrf = owner.csrfOf(CASES + "?project=" + project);
        owner.perform(owner.form(TAGS + "/state", form, csrf))
                .andExpect(redirectedUrl(CASES + filters + "&manageTags=true&limit=25"));

        form = change(project, "SLOW", "state", "ACTIVE", 1);
        form.set("returnTo", "https://example.invalid/tests?project=" + project);
        owner.perform(owner.form(TAGS + "/state", form, csrf))
                .andExpect(redirectedUrl(CASES + "?project=" + project + "&manageTags=true&limit=25"));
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

        Page first = page(owner, CASES + "?project=" + project + "&tag=SMOKE&limit=1", "en");
        assertThat(first.texts("/page/items", "/title")).containsExactly("First tagged");
        assertThat(first.flag("/hasFilters")).isTrue();
        assertThat(first.texts("/filter/tag", "")).containsExactly("SMOKE");
        assertThat(first.entry("/tags", "/code", "SMOKE").at("/state").asString()).isEqualTo("RETIRED");
        String next = Objects.requireNonNull(first.text("/paging/nextHref"));
        assertThat(page(owner, next, "en").texts("/page/items", "/title")).containsExactly("Second tagged");
        assertThat(page(owner, CASES + "?project=" + project + "&tag=SLOW", "en").texts("/page/items", "/title")).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9781")
    @Test
    @DisplayName("the form of a case offers the active tags of its project and the retired ones that the case has, the chosen ones first; a tag that was retired meanwhile is refused on the tags")
    void theTagsOfACaseAreChosen() throws Exception {
        String project = testsProject();
        Browser owner = Browser.signedIn(mvc);
        String newCase = "/tests/new?project=" + project;
        assertThat(page(owner, newCase, "en").at("/tagChoices").size()).isZero();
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
        Page refused = refused(owner, caseUrl + "/edit", edit, csrf, 400);
        assertThat(refused.fieldErrors().get("tags")).contains("A tag that was chosen is no longer active");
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
