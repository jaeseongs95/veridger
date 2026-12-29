// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.time.Clock;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.admin.reauth.ReauthSession;
import org.veridger.admin.support.AdminTest;
import org.veridger.admin.support.Browser;
import org.veridger.admin.support.Seeds;
import org.veridger.admin.support.Seeds.Seeded;
import org.veridger.application.admin.StepUpState;
import org.veridger.application.workrule.WorkRuleModels.DraftInput;
import org.veridger.application.workrule.WorkRuleModels.DraftItemView;
import org.veridger.application.workrule.WorkRuleModels.LinkedSetView;
import org.veridger.application.workrule.WorkRuleReadService;
import org.veridger.application.workrule.WorkRuleSetService;
import org.veridger.domain.workrule.WorkRuleDraftAction;
import org.veridger.domain.workrule.WorkRuleSetState;
import org.veridger.testing.TestOwners;
import tools.jackson.databind.json.JsonMapper;

/** The work rules through the JSON API: publication, export, import and the shared sets, as an owner who is signed in. */
@VeridgerKind("INT")
@AdminTest
@RequiredArgsConstructor
class RuleApiTest {

    private static final AtomicInteger SEQ = new AtomicInteger();
    private static final String REASON = "Publish the rules of this set";

    private final MockMvc mvc;
    private final Seeds seeds;
    private final WorkRuleReadService read;
    private final WorkRuleSetService sets;
    private final JsonMapper json;
    private final Clock clock;

    private Browser owner;
    private String csrf;

    @BeforeEach
    void signIn() throws Exception {
        owner = Browser.signedIn(mvc);
        csrf = owner.csrfOf("/rule-sets");
    }

    private ResultActions get(String address) throws Exception {
        return owner.perform(owner.get(address).accept(MediaType.APPLICATION_JSON));
    }

    private ResultActions send(HttpMethod method, String address, Map<String, @Nullable Object> body) throws Exception {
        return owner.perform(owner.json(address, csrf, json.writeValueAsString(body)).with(request -> {
            request.setMethod(method.name());
            return request;
        }));
    }

    private ResultActions post(String address, Map<String, @Nullable Object> body) throws Exception {
        return send(HttpMethod.POST, address, body);
    }

    private static Map<String, @Nullable Object> confirmingAnother(Map<String, @Nullable Object> body) {
        Map<String, @Nullable Object> changed = new HashMap<>(body);
        changed.put("confirm", "OTHER");
        return changed;
    }

    private static <T> T answer(ResultActions result, String path) throws Exception {
        return JsonPath.read(result.andReturn().getResponse().getContentAsString(), path);
    }

    private static String newCode() {
        return "RAP" + SEQ.incrementAndGet();
    }

    private String sharedSet() {
        String code = newCode();
        sets.addSharedSet(code, "Shared rules", TestOwners.OWNER);
        return code;
    }

    private static DraftInput draft(String title, String body, @Nullable String sourceQuote, @Nullable String overrides) {
        return new DraftInput(null, WorkRuleDraftAction.ADD, "SHOULD", List.of("BEFORE_REVIEW", "BEFORE_RELEASE"), "REVIEWER",
                "SECURITY", null, sourceQuote, overrides, null, title, body);
    }

    private static DraftInput draft(String title) {
        return draft(title, "The body of the rule.", null, null);
    }

    private void publish(String setCode) throws Exception {
        post("/api/rule-sets/" + setCode + "/publications",
                Map.of("expectedDraftRev", seeds.shownDraftRev(setCode), "reason", REASON)).andExpect(status().isCreated());
    }

    /** What the session holds after the owner re-authenticated: one proof, for one action. */
    private void reauthenticate() {
        ReauthSession.markVerified(owner.session(), StepUpState.METHOD_TOKEN, clock.instant());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10216")
    @Test
    @DisplayName("a publication names the draft revision of its preview: without it the answer is 400 for expectedDraftRev, after a draft was staged since it is 409 VERSION_CONFLICT, and nothing is published; with the revision of a new preview the drafts are published")
    void aPublicationPublishesWhatItsPreviewShowed() throws Exception {
        Seeded project = seeds.project();
        String publications = "/api/rule-sets/" + project.code() + "/publications";
        seeds.stageDraft(project.code(), draft("Seen"));
        ResultActions preview = get(publications + "/preview").andExpect(status().isOk())
                .andExpect(jsonPath("$.diff.added[0].title").value("Seen"))
                .andExpect(jsonPath("$.affectedProjects[0].projectId").value(project.project()));
        int seen = answer(preview, "$.draftRev");
        seeds.stageDraft(project.code(), draft("Staged since"));

        post(publications, Map.of("reason", REASON)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].path").value("expectedDraftRev"));
        post(publications, Map.of("reason", REASON, "expectedDraftRev", seen)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("VERSION_CONFLICT"));
        assertThat(read.findSet(project.code()).latestRevNo()).isNull();

        int now = answer(get(publications + "/preview"), "$.draftRev");
        post(publications, Map.of("reason", REASON, "expectedDraftRev", now)).andExpect(status().isCreated())
                .andExpect(jsonPath("$.setRevNo").value(1)).andExpect(jsonPath("$.newVersions.length()").value(2))
                .andExpect(jsonPath("$.affectedProjects[0].projectId").value(project.project()));
        assertThat(read.revisionsOfSet(project.code())).singleElement().satisfies(revision -> {
            assertThat(revision.publishedBy()).isEqualTo("token:owner");
            assertThat(revision.reason()).isEqualTo(REASON);
        });
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10217")
    @Test
    @DisplayName("a set becomes one of every project, and is published as one, only with its code repeated and a re-authentication for each of the two: a wrong code is 400 for confirm and keeps the re-authentication, as does a publication without a change, and without one the answer is 403 REAUTH_REQUIRED and nothing changed")
    void aChangeForEveryProjectIsConfirmedAndReauthenticated() throws Exception {
        String code = sharedSet();
        // the switch puts the published rules in effect for every project, so only a set that has some asks for the proof
        seeds.stageDraft(code, draft("Already published"));
        publish(code);
        String allProjects = "/api/rule-sets/" + code + "/all-projects";
        Map<String, @Nullable Object> on = Map.of("allProjects", true, "reason", "These rules are for every project", "confirm", code);
        try {
            send(HttpMethod.PUT, allProjects, on).andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value("REAUTH_REQUIRED"));
            reauthenticate();
            send(HttpMethod.PUT, allProjects, confirmingAnother(on)).andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.errors[0].path").value("confirm"));
            assertThat(read.findSet(code).allProjects()).isFalse();
            send(HttpMethod.PUT, allProjects, on).andExpect(status().isOk());
            assertThat(read.findSet(code).allProjects()).isTrue();

            seeds.stageDraft(code, draft("For every project"));
            String publications = "/api/rule-sets/" + code + "/publications";
            Map<String, @Nullable Object> publication = Map.of("expectedDraftRev", seeds.shownDraftRev(code), "reason", REASON,
                    "confirm", code);
            post(publications, publication).andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value("REAUTH_REQUIRED"));
            reauthenticate();
            post(publications, confirmingAnother(publication)).andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.errors[0].path").value("confirm"));
            assertThat(read.findSet(code).latestRevNo()).isEqualTo(1L);
            post(publications, publication).andExpect(status().isCreated());
            assertThat(read.findSet(code).latestRevNo()).isEqualTo(2L);

            reauthenticate();
            post(publications, Map.of("expectedDraftRev", seeds.shownDraftRev(code), "reason", REASON, "confirm", code))
                    .andExpect(jsonPath("$.code").value("NO_CHANGE"));
            seeds.stageDraft(code, draft("For every project too"));
            post(publications, Map.of("expectedDraftRev", seeds.shownDraftRev(code), "reason", REASON, "confirm", code))
                    .andExpect(status().isCreated());
        } finally {
            // the other tests of the context have projects of their own, which this set would apply to
            sets.setAllProjects(code, false, "The test of the set is over", TestOwners.OWNER);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10218")
    @ParameterizedTest
    @ValueSource(strings = {"en", "ko"})
    @DisplayName("the exported document of a project, imported as it is, gives drafts with the same title, body, level, phases, role, kind, source quote and overridden rule; its preview shows them and stages nothing")
    void anExportComesBackAsTheSameDrafts(String lang) throws Exception {
        Seeded project = seeds.project();
        String shared = sharedSet();
        String overridden = seeds.stageDraft(shared, draft("Overridden")).ruleId();
        publish(shared);
        DraftItemView first = seeds.stageDraft(project.code(), draft("Quoted (v2): `title`",
                "- MUST look like an item\n\n### X-R-0001 (v1): forged\n> quoted\n", "The first line\n#### Source Quote", overridden));
        DraftItemView second = seeds.stageDraft(project.code(), draft("Second"));
        publish(project.code());
        String target = sharedSet();
        String imports = "/api/rule-sets/" + target + "/imports";

        ResultActions export = get("/api/projects/" + project.project() + "/rules/export?lang=" + lang).andExpect(status().isOk())
                .andExpect(jsonPath("$.lang").value(lang)).andExpect(jsonPath("$.rulesRev").value(1));
        String content = answer(export, "$.content");
        assertThat(content).isEqualTo(read.renderMarkdown(project.project(), lang));
        ResultActions preview = post(imports + "/preview", Map.of("content", content)).andExpect(status().isOk());
        assertThat(read.draftsOfSet(target)).isEmpty();
        ResultActions imported = post(imports, Map.of("content", content, "expectedDraftRev", answer(preview, "$.draftRev")))
                .andExpect(status().isCreated());

        List<DraftItemView> drafts = read.draftsOfSet(target);
        assertThat(drafts).usingRecursiveFieldByFieldElementComparatorIgnoringFields("ruleId", "setCode", "sortOrder", "version")
                .containsExactly(first, second);
        List<String> previewed = answer(preview, "$.items[*].ruleId");
        assertThat(previewed).containsExactlyElementsOf(drafts.stream().map(DraftItemView::ruleId).toList());
        int draftRev = answer(imported, "$.draftRev");
        assertThat(draftRev).isEqualTo((int) seeds.shownDraftRev(target));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10219")
    @Test
    @DisplayName("an import names the draft revision that its caller read: without it the answer is 400 for expectedDraftRev, after a draft was staged since it is 409 VERSION_CONFLICT, and no draft is added")
    void anImportFromAnOldReadIsRefused() throws Exception {
        String code = sharedSet();
        String imports = "/api/rule-sets/" + code + "/imports";
        long seen = seeds.shownDraftRev(code);
        seeds.stageDraft(code, draft("Staged since"));

        post(imports, Map.of("content", "- MUST be read")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].path").value("expectedDraftRev"));
        post(imports, Map.of("content", "- MUST be read", "expectedDraftRev", seen)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("VERSION_CONFLICT"));

        assertThat(read.draftsOfSet(code)).extracting(DraftItemView::title).containsExactly("Staged since");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10220")
    @Test
    @DisplayName("the check of an exported document compares it in the language of its header: the same document matches, a changed one names its first different line, and one without content is 400 for content")
    void anExportedDocumentIsChecked() throws Exception {
        Seeded project = seeds.project();
        seeds.stageDraft(project.code(), draft("Checked"));
        publish(project.code());
        String check = "/api/projects/" + project.project() + "/rules/export/check";
        String content = read.renderMarkdown(project.project(), "ko");

        post(check, Map.of("content", content)).andExpect(status().isOk()).andExpect(jsonPath("$.matches").value(true))
                .andExpect(jsonPath("$.lang").value("ko")).andExpect(jsonPath("$.firstDifferentLine").value(0));
        post(check, Map.of("content", content.replace("# 작업 규칙", "# 다른 규칙"))).andExpect(status().isOk())
                .andExpect(jsonPath("$.matches").value(false)).andExpect(jsonPath("$.firstDifferentLine").value(3));
        post(check, Map.of("lang", "ko")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].path").value("content"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10221")
    @Test
    @DisplayName("a shared set is added, listed, renamed and retired; a rename that names another name than the set has is 409 CHANGED_SINCE_READ, one that names none is 400 for expectedName, and the set keeps its name")
    void aSharedSetIsManaged() throws Exception {
        String code = newCode();
        String address = "/api/rule-sets/" + code;
        post("/api/rule-sets", Map.of("setCode", code, "name", "First name")).andExpect(status().isCreated())
                .andExpect(jsonPath("$.setCode").value(code));

        send(HttpMethod.PUT, address + "/name", Map.of("name", "Second name", "expectedName", "Older name"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("CHANGED_SINCE_READ"));
        send(HttpMethod.PUT, address + "/name", Map.of("name", "Second name")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].path").value("expectedName"));
        assertThat(read.findSet(code).name()).isEqualTo("First name");
        send(HttpMethod.PUT, address + "/name", Map.of("name", "Second name", "expectedName", "First name"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.name").value("Second name"));
        get("/api/rule-sets").andExpect(status().isOk())
                .andExpect(jsonPath("$.ruleSets[?(@.setCode == '" + code + "')].name").value("Second name"));
        post(address + "/retire", Map.of()).andExpect(status().isOk()).andExpect(jsonPath("$.state").value("RETIRED"));
        assertThat(read.findSet(code).state()).isEqualTo(WorkRuleSetState.RETIRED);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10222")
    @Test
    @DisplayName("a shared set is linked to a project at its place and unlinked; each answer has the new revision of the rules of the project, or none when the set has published nothing")
    void aSharedSetIsLinkedAndUnlinked() throws Exception {
        Seeded project = seeds.project();
        String links = "/api/projects/" + project.project() + "/rule-sets";
        String unpublished = sharedSet();
        String published = sharedSet();
        seeds.stageDraft(published, draft("Shared"));
        publish(published);

        post(links, Map.of("setCode", unpublished)).andExpect(status().isCreated())
                .andExpect(jsonPath("$.affectedProject").value((Object) null));
        post(links, Map.of("setCode", published, "sortOrder", 5)).andExpect(status().isCreated())
                .andExpect(jsonPath("$.affectedProject.rulesRev").value(1));
        assertThat(read.linkedSetsOfProject(project.project())).extracting(LinkedSetView::setCode)
                .containsExactly(published, unpublished);

        send(HttpMethod.DELETE, links + "/" + published, Map.of()).andExpect(status().isOk())
                .andExpect(jsonPath("$.affectedProject.rulesRev").value(2));
        assertThat(read.linkedSetsOfProject(project.project())).extracting(LinkedSetView::setCode).containsExactly(unpublished);
    }
}
