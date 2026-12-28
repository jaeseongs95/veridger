// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.MatchResult;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.http.HttpHeaders;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultMatcher;
import org.springframework.util.MultiValueMap;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.admin.support.AdminTest;
import org.veridger.admin.support.Browser;
import org.veridger.admin.support.Browser.Form;
import org.veridger.admin.support.Seeds;
import org.veridger.admin.support.Seeds.Seeded;
import org.veridger.application.admin.GrantService;
import org.veridger.application.admin.GrantService.GrantCommand;
import org.veridger.application.admin.ProjectAttributeService;
import org.veridger.application.workrule.WorkRuleSetService;
import org.veridger.domain.model.ProjectAttrInput;
import org.veridger.testing.TestOwners;

/** A form that comes back refused marks the inputs that are wrong, and each of them is described by its reason. */
@VeridgerKind("INT")
@AdminTest
@RequiredArgsConstructor
class RefusedInputsTest {

    private static final Pattern MARKED = Pattern.compile("<[a-z]+\\b(?:[^>\"]|\"[^\"]*\")*aria-invalid=\"true\"(?:[^>\"]|\"[^\"]*\")*>");
    private static final Pattern DESCRIBED = Pattern.compile("aria-describedby=\"([^\"]+)\"");
    private static final String LONG = "x".repeat(4001);

    private final MockMvc mvc;
    private final Seeds seeds;
    private final WorkRuleSetService sets;
    private final GrantService grants;
    private final ProjectAttributeService attributes;

    /**
     * The page with the form, where it is sent, what is sent, and the ids of the sentences of the wrong inputs. In braces: {p} the
     * project, {m} its milestone, {d} the shown draft of its rules, {c} the page of a test case, {i} an issue, {a} an author with a
     * grant and {s} the name of a preset that exists.
     */
    static Stream<Arguments> refusals() {
        return Stream.of(
                Arguments.of("/milestones?project={p}", "/milestones", Form.of("project", "{p}", "name", LONG),
                        List.of("modal-milestone-add-name-error")),
                Arguments.of("/milestones/workspace?project={p}&milestoneId={m}&kind=issue", "/milestones/workspace/items",
                        Form.of("project", "{p}", "milestoneId", "{m}", "kind", "issue", "operationKey", "refused-item",
                                "title", "A title", "symptom", "A symptom", "rootCause", "A cause", "severity", "NOT_A_CODE",
                                "category", "ARC", "reason", "A reason to keep"), List.of("item-severity-error")),
                Arguments.of("/milestones/workspace?project={p}&milestoneId={m}&kind=issue", "/milestones/workspace/items",
                        Form.of("project", "{p}", "milestoneId", "{m}", "kind", "issue", "operationKey", "refused-category",
                                "title", "A title", "symptom", "A symptom", "rootCause", "A cause", "severity", "P2",
                                "category", "NOT_A_CODE", "reason", "A reason to keep"), List.of("item-category-error")),
                Arguments.of("/rule-sets", "/rule-sets", Form.of("code", "lower", "name", "A name"), List.of("set-code-error")),
                Arguments.of("/projects/{p}/rules", "/projects/{p}/rules/drafts",
                        Form.of("action", "ADD", "expectedDraftRev", "{d}", "title", "A rule", "level", "MUST", "role", "ALL",
                                "kindCode", "PROCESS", "phases", "GENERAL", "sortOrder", "10", "body", LONG,
                                "operationKey", "refused-draft"), List.of("new-rule-body-error")),
                Arguments.of("/projects/{p}/rules", "/projects/{p}/rules/publish", Form.of("expectedDraftRev", "{d}", "reason", "short"),
                        List.of("publish-reason-error")),
                Arguments.of("/projects/{p}/rules", "/projects/{p}/rules/sets/link", Form.of("setCode", "lower",
                        "operationKey", "refused-link"),
                        List.of("link-set-code-error")),
                Arguments.of("/oauth?tab=keys", "/oauth/keys/rotate", Form.of("note", LONG, "returnTo", "/oauth?tab=keys"),
                        List.of("oauth-key-rotate-note-error")),
                Arguments.of("/grants", "/grants/author", Form.of("author", "claude:refused-inputs", "alias", "A session",
                        "shownAlias", Form.UNNAMED, "project", "{p}"), List.of("enrolled-scopes-error")),
                Arguments.of("/projects/{p}/ci", "/projects/{p}/ci/tokens",
                        Form.of("label", "A token", "milestoneId", "no-such-milestone", "ttlDays", "30"),
                        List.of("ci-token-milestone-error")),
                Arguments.of("/driver", "/driver", Form.of("jar", "/a.jar", "className", " "), List.of("className-error")),
                Arguments.of("{c}", "{c}/edit", caseEdit("   ", "Another purpose"), List.of("edit-tc-title-error")),
                Arguments.of("{c}", "{c}/edit", caseEdit("Another title", ""), List.of("edit-tc-purpose-error")),
                Arguments.of("{c}", "{c}/specs", Form.of("specId", "no id", "operationKey", "refused-spec"),
                        List.of("link-spec-error")),
                Arguments.of("/tests/new?project={p}", "/tests", Form.of("project", "{p}", "kind", "UNIT", "title", "A title",
                        "purpose", "A purpose", "milestoneIds", "no\u0007id", "operationKey", "refused-milestones"),
                        List.of("case-milestoneIds-error")),
                Arguments.of("/codes", "/codes", Form.of("group", "ISSUE_CATEGORY", "code", "REFUSED", "nameKo", "거절",
                        "sortOrder", "1", "state", "NOPE"), List.of("state-error")),
                Arguments.of("/codes", "/codes", Form.of("group", "ISSUE_CATEGORY", "code", "bad code", "nameKo", "이름"),
                        List.of("code-error")),
                Arguments.of("/codes", "/codes", Form.of("group", "ISSUE_CATEGORY", "code", "REFUSED", "nameKo", "  "),
                        List.of("nameKo-error")),
                Arguments.of("/grants", "/grants/alias", Form.of("author", "{a}", "alias", "  "), List.of("session-alias-name-error")),
                Arguments.of("/grants", "/grants/sync", Form.of("author", "{a}", "project", "{p}", "scopes", "issue_create",
                        "expiresAt", "soon"), List.of("edit-scopes-expires-error")),
                Arguments.of("/grants", "/grants/author", Form.of("author", "{a}", "alias", "Named", "shownAlias", Form.UNNAMED,
                        "project", "{p}", "scopes", "task_create", "expiresAt", "soon"), List.of("enrolled-expires-error")),
                Arguments.of("/grants", "/grants/presets", Form.of("name", " ", "scopes", "read"), List.of("preset-editor-name-error")),
                Arguments.of("/grants", "/grants/presets", Form.of("name", "{s}", "scopes", "read"), List.of("preset-editor-name-error")),
                Arguments.of("/issues/{i}", "/issues/{i}/status", Form.of("version", "1", "to", "IN_PROGRESS", "reason", "short",
                        "operationKey", "refused-status"), List.of("status-reason-error")));
    }

    private static MultiValueMap<String, String> caseEdit(String title, String purpose) {
        return Form.of("projectId", "{p}", "expectedVersion", "0", "title", title, "purpose", purpose, "steps", "", "state", "ACTIVE",
                "operationKey", "refused-edit");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10330")
    @ParameterizedTest
    @MethodSource("refusals")
    @DisplayName("a refused form marks exactly the inputs that are wrong, and each names the sentence with its reason")
    void aRefusedFormMarksItsWrongInputs(String page, String action, MultiValueMap<String, String> fields, List<String> sentences)
            throws Exception {
        Browser owner = Browser.signedIn(mvc);
        Places places = new Places(owner);
        MultiValueMap<String, String> form = Form.of();
        for (var field : fields.entrySet()) {
            for (String value : field.getValue()) {
                form.add(field.getKey(), places.fill(value));
            }
        }

        String html = owner.perform(owner.form(places.fill(action), form, owner.csrfOf(places.fill(page)))
                        .header(HttpHeaders.ACCEPT_LANGUAGE, "en"))
                .andExpect(status().is4xxClientError()).andReturn().getResponse().getContentAsString();

        List<String> described = MARKED.matcher(html).results().map(MatchResult::group).map(RefusedInputsTest::sentenceOf).toList();
        assertThat(described).containsExactlyElementsOf(sentences);
        assertThat(described).allSatisfy(id -> assertThat(html).containsPattern("id=\"" + id + "\" class=\"field-error\"[^>]*>[^<]+</p>"));
    }

    /** What the rows name in braces; what costs more than a project is made only when a row names it. */
    private final class Places {

        private final Browser owner;
        private final Seeded project;
        private final String milestone;
        private final String draftRev;
        private @Nullable String testCase;
        private @Nullable String issue;
        private @Nullable String author;
        private @Nullable String preset;

        Places(Browser owner) {
            this.owner = owner;
            project = seeds.project();
            sets.addSharedSet("S" + project.code(), "A set to link", TestOwners.OWNER);
            seeds.milestone(project, "Spring");
            milestone = seeds.milestoneId(project, "Spring");
            draftRev = Long.toString(seeds.shownDraftRev(project.code()));
            attributes.set(project.project(), List.of(new ProjectAttrInput("test_cases", List.of("Y"), null)), null,
                    TestOwners.OWNER);
        }

        String fill(String text) throws Exception {
            String filled = text.replace("{p}", project.project()).replace("{m}", milestone).replace("{d}", draftRev);
            if (filled.contains("{c}")) {
                filled = filled.replace("{c}", testCase());
            }
            if (filled.contains("{i}")) {
                filled = filled.replace("{i}", issue());
            }
            if (filled.contains("{a}")) {
                filled = filled.replace("{a}", author());
            }
            if (filled.contains("{s}")) {
                filled = filled.replace("{s}", preset());
            }
            return filled;
        }

        /** The page of a test case with a title, a purpose and steps, added on the page of a new case. */
        private String testCase() throws Exception {
            String made = testCase;
            if (made == null) {
                made = Objects.requireNonNull(owner.perform(owner.form("/tests", Form.of("project", project.project(),
                                "kind", "UNIT", "title", "Title kept", "purpose", "Purpose kept", "steps", "Steps kept",
                                "operationKey", UUID.randomUUID().toString()), owner.csrfOf("/tests/new?project=" + project.project())))
                        .andExpect(status().is3xxRedirection()).andReturn().getResponse().getRedirectedUrl());
                testCase = made;
            }
            return made;
        }

        private String issue() {
            String made = issue;
            if (made == null) {
                made = seeds.issue(project, "Issue whose state is changed");
                issue = made;
            }
            return made;
        }

        private String author() {
            String made = author;
            if (made == null) {
                made = "claude:refused-" + UUID.randomUUID();
                grants.grant(new GrantCommand(made, project.project(), List.of("issue_create"), null, null), TestOwners.OWNER);
                author = made;
            }
            return made;
        }

        private String preset() throws Exception {
            String made = preset;
            if (made == null) {
                made = "Refused " + UUID.randomUUID();
                owner.perform(owner.form("/grants/presets", Form.of("name", made, "scopes", "read"), owner.csrfOf("/grants")))
                        .andExpect(status().is3xxRedirection());
                preset = made;
            }
            return made;
        }
    }

    /** The last id that the marked tag is described by: the one of its sentence, behind the one of its hint. */
    private static String sentenceOf(String tag) {
        return DESCRIBED.matcher(tag).results().map(found -> found.group(1)).map(ids -> ids.substring(ids.lastIndexOf(' ') + 1))
                .findFirst().orElse(tag);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10483")
    @Test
    @DisplayName("a refusal that no input stands for is told in the alert of the page, and what was typed stays")
    void aRefusalWithoutAnInputIsToldInTheAlert() throws Exception {
        Browser owner = Browser.signedIn(mvc);
        Places places = new Places(owner);
        String page = places.fill("{c}");
        String unknown = places.project.code() + "-S-9999";

        assertThat(refused(owner, page, page + "/specs", Form.of("specId", unknown, "operationKey", UUID.randomUUID().toString()),
                status().isNotFound()))
                .containsPattern("role=\"alert\"[^>]*>\\s*<div class=\"alert-title\">Could not save the form</div>\\s*<p>[^<]*" + unknown)
                .containsPattern("id=\"link-spec\"[^>]*value=\"" + unknown + "\"");
        assertThat(refused(owner, page, page + "/milestones", Form.of("milestoneId", "ms-unknown", "operationKey",
                UUID.randomUUID().toString()), status().is4xxClientError()))
                .contains("<div class=\"alert-title\">Could not save the form</div>");

        seeds.milestone(places.project, "Autumn");
        String list = places.fill("/milestones?project={p}");
        assertThat(refused(owner, list, "/milestones/edit", Form.of("project", places.project.project(), "milestoneId",
                seeds.milestoneId(places.project, "Autumn"), "version", "0", "name", "Spring"), status().isConflict()))
                .contains("<div class=\"alert-title\">Could not save the form</div>");

        assertThat(refused(owner, "/oauth", "/oauth/grants/revoke-selected", Form.of("returnTo", "/oauth?tab=connections"),
                status().isBadRequest())).contains("Select at least one connection to revoke.").doesNotContain("family_ids");
    }

    /** The English page that answers the form with {@code refusal}. */
    private static String refused(Browser owner, String page, String uri, MultiValueMap<String, String> form, ResultMatcher refusal)
            throws Exception {
        return owner.perform(owner.form(uri, form, owner.csrfOf(page)).header(HttpHeaders.ACCEPT_LANGUAGE, "en"))
                .andExpect(refusal).andReturn().getResponse().getContentAsString();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10331")
    @Test
    @DisplayName("an added project that is there already marks the ID when the ID is taken and the code when only the code is")
    void aTakenProjectNamesWhatIsTaken() throws Exception {
        Seeded taken = seeds.project();
        String free = "free-" + taken.project();

        assertThat(refusedProject(taken.project(), "F" + taken.code())).containsExactly("id-error");
        assertThat(refusedProject(free, taken.code())).containsExactly("code-error");
    }

    private List<String> refusedProject(String id, String code) throws Exception {
        Browser owner = Browser.signedIn(mvc);
        String html = owner.perform(owner.form("/projects", Form.of("id", id, "code", code, "title", "A title"),
                        owner.csrfOf("/projects"))).andExpect(status().isConflict()).andReturn().getResponse().getContentAsString();
        return MARKED.matcher(html).results().map(MatchResult::group).map(RefusedInputsTest::sentenceOf).toList();
    }
}
