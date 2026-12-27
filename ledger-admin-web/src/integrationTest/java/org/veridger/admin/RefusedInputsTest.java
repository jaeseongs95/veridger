// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.regex.MatchResult;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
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
import org.veridger.application.workrule.WorkRuleSetService;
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

    /** The page with the form, where it is sent, what is sent, and the ends of the ids of the sentences of the wrong inputs. */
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
                Arguments.of("/driver", "/driver", Form.of("jar", "/a.jar", "className", " "), List.of("className-error")));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10330")
    @ParameterizedTest
    @MethodSource("refusals")
    @DisplayName("a refused form marks exactly the inputs that are wrong, and each names the sentence with its reason")
    void aRefusedFormMarksItsWrongInputs(String page, String action, MultiValueMap<String, String> fields, List<String> sentences)
            throws Exception {
        Seeded project = seeds.project();
        sets.addSharedSet("S" + project.code(), "A set to link", TestOwners.OWNER);
        seeds.milestone(project, "Spring");
        String milestone = seeds.milestoneId(project, "Spring");
        String draftRev = Long.toString(seeds.shownDraftRev(project.code()));
        MultiValueMap<String, String> form = Form.of();
        fields.forEach((name, values) -> values.forEach(value -> form.add(name, filled(value, project, milestone, draftRev))));
        Browser owner = Browser.signedIn(mvc);

        String html = owner.perform(owner.form(filled(action, project, milestone, draftRev), form,
                        owner.csrfOf(filled(page, project, milestone, draftRev))).header(HttpHeaders.ACCEPT_LANGUAGE, "en"))
                .andExpect(status().is4xxClientError()).andReturn().getResponse().getContentAsString();

        List<String> described = MARKED.matcher(html).results().map(MatchResult::group).map(RefusedInputsTest::sentenceOf).toList();
        assertThat(described).containsExactlyElementsOf(sentences);
        assertThat(described).allSatisfy(id -> assertThat(html).containsPattern("id=\"" + id + "\" class=\"field-error\"[^>]*>[^<]+</p>"));
    }

    private static String filled(String text, Seeded project, String milestone, String draftRev) {
        return text.replace("{p}", project.project()).replace("{m}", milestone).replace("{d}", draftRev);
    }

    /** The last id that the marked tag is described by: the one of its sentence, behind the one of its hint. */
    private static String sentenceOf(String tag) {
        return DESCRIBED.matcher(tag).results().map(found -> found.group(1)).map(ids -> ids.substring(ids.lastIndexOf(' ') + 1))
                .findFirst().orElse(tag);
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
