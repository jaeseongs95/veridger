// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import com.jayway.jsonpath.JsonPath;
import lombok.RequiredArgsConstructor;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.util.MultiValueMap;
import org.springframework.web.servlet.FlashMap;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.admin.support.Browser.Form;
import org.veridger.admin.support.Browser;
import org.veridger.admin.support.FullAdminTest;
import org.veridger.admin.support.Page;
import org.veridger.admin.support.PasskeyCeremonies;
import org.veridger.admin.support.Seeds.Seeded;
import org.veridger.admin.support.Seeds;
import org.veridger.admin.support.TestPasskeys;
import org.veridger.application.admin.GrantService.GrantCommand;
import org.veridger.application.admin.GrantService;
import org.veridger.application.workrule.WorkRuleModels.DraftInput;
import org.veridger.application.workrule.WorkRuleModels.DraftItemView;
import org.veridger.application.workrule.WorkRuleModels.RuleItemView;
import org.veridger.application.workrule.WorkRuleModels.RuleSetView;
import org.veridger.application.workrule.WorkRuleModels.RulesSnapshot;
import org.veridger.application.workrule.WorkRulePublishService;
import org.veridger.application.workrule.WorkRuleReadService;
import org.veridger.application.workrule.WorkRuleSetService;
import org.veridger.application.write.RuleDecideCommand;
import org.veridger.application.write.RuleProposeCommand;
import org.veridger.application.write.RulesPublishCommand;
import org.veridger.application.write.WorkRuleWriteService;
import org.veridger.attestation.ProductVersion;
import org.veridger.domain.workrule.WorkRuleDraftAction;
import org.veridger.testing.SoftwarePasskey;
import org.veridger.testing.TestOwners;
import org.veridger.testplatform.database.TestSql;

/**
 * End-to-end verification of the admin web work-rules console ({@code /projects/{id}/rules}, {@code /rule-sets},
 * {@code /rule-sets/{code}}), project enforcement settings, CHECK-mode owner completion warnings and per-sign-in-method
 * passkey re-authentication for global rule sets. What the screens show of it is tested with the components
 * (frontend/test).
 */
@VeridgerKind("INT")
@FullAdminTest
@RequiredArgsConstructor
class WorkRulesWebTest {

    private static final AtomicInteger SEQ = new AtomicInteger();
    private static final String FORM_KEY = "[0-9a-f-]{36}";

    private final MockMvc mvc;
    private final Seeds seeds;
    private final WorkRuleReadService workRulesRead;
    private final WorkRulePublishService workRulePublish;
    private final WorkRuleSetService workRuleSets;
    private final WorkRuleWriteService workRuleWrites;
    private final GrantService grants;
    private final TestSql jdbc;

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7936")
    @Test
    @DisplayName("AC1 & AC2: owner adds 2 rules and publishes with RULE_PUBLISH audit; preview diff matches revision diff, NO_CHANGE disabled, VERSION_CONFLICT blocks stale publish")
    void ac1And2_addPublishPreviewConflictAndNoChange() throws Exception {
        Seeded p = seeds.project();
        Browser owner = Browser.signedIn(mvc);
        String csrf = owner.csrfOf("/projects/" + p.project() + "/rules");

        owner.perform(owner.form("/projects/" + p.project() + "/rules/drafts", Form.of(
                "collect", "true", "action", "ADD", "operationKey", UUID.randomUUID().toString(),
                "expectedDraftRev", Long.toString(seeds.shownDraftRev(p.code())),
                "title", "Run tests first", "level", "MUST", "phases", "BEFORE_COMPLETE",
                "role", "ALL", "kindCode", "QUALITY", "sortOrder", "10", "body", "Run the full test suite before completing."), csrf))
                .andExpect(redirectedUrl("/projects/" + p.project() + "/rules?tab=rules"));

        owner.perform(owner.form("/projects/" + p.project() + "/rules/drafts", Form.of(
                "collect", "true", "action", "ADD", "operationKey", UUID.randomUUID().toString(),
                "expectedDraftRev", Long.toString(seeds.shownDraftRev(p.code())),
                "title", "Document changes", "level", "SHOULD", "phases", "GENERAL",
                "role", "AUTHOR", "kindCode", "DOCS", "sortOrder", "20", "body", "Update docs when behavior changes."), csrf))
                .andExpect(redirectedUrl("/projects/" + p.project() + "/rules?tab=rules"));

        Page preview = owner.page("/projects/" + p.project() + "/rules?tab=publish");
        assertThat(preview.texts("/preview/diff/added", "/title")).containsExactlyInAnyOrder("Run tests first", "Document changes");
        long previewDraftRev = workRulesRead.findProjectSet(p.project()).draftRev();

        // Simulate concurrent draft edit in another window -> stale publish must fail VERSION_CONFLICT
        seeds.stageDraft(workRulesRead.findProjectSet(p.project()).setCode(),
                new DraftInput(null, WorkRuleDraftAction.ADD, "SHOULD", List.of("GENERAL"), "ALL", "PROCESS", null,
                        null, null, 30, "Third rule concurrently staged", "Added concurrently."));
        Page conflict = Page.of(owner.perform(owner.form("/projects/" + p.project() + "/rules/publish", Form.of(
                "expectedDraftRev", Long.toString(previewDraftRev),
                "reason", "Publish initial project work rules from preview"), csrf))
                .andExpect(status().isConflict()));
        // the form keeps the drafts that its page showed, so the way on is to load the page anew
        assertThat(conflict.refusal()).startsWith("The content changed after you opened this page, so nothing was saved.");
        assertThat(conflict.flag("/formOutdated")).isTrue();
        assertThat(conflict.texts("/preview/diff/added", "/title")).hasSize(3).contains("Third rule concurrently staged");
        assertThat(conflict.text("/refusedPublication/reason")).isEqualTo("Publish initial project work rules from preview");
        assertThat(conflict.text("/draftRev")).isEqualTo(Long.toString(previewDraftRev));
        assertThat(workRulesRead.readRules(p.project(), null, null, true, null, "json", "en").rulesRev())
                .isZero();

        // Re-read updated draft_rev and publish cleanly
        long freshDraftRev = workRulesRead.findProjectSet(p.project()).draftRev();
        owner.perform(owner.form("/projects/" + p.project() + "/rules/publish", Form.of(
                "expectedDraftRev", Long.toString(freshDraftRev),
                "reason", "Publish initial project work rules cleanly"), csrf))
                .andExpect(redirectedUrl("/projects/" + p.project() + "/rules?tab=revisions"));

        RulesSnapshot snap = workRulesRead.readRules(p.project(), null, null, true, null, "json", "en");
        assertThat(snap.rulesRev()).isEqualTo(1L);
        assertThat(snap.rules()).hasSize(3);

        Integer auditCount = jdbc.sql(
                "SELECT COUNT(*) FROM owner_audit WHERE operation = 'RULE_PUBLISH' AND subject = :code AND detail LIKE '%Publish initial project work rules cleanly%'")
                .param("code", workRulesRead.findProjectSet(p.project()).setCode())
                .query(Integer.class).single();
        assertThat(auditCount).isEqualTo(1);

        // Revision diff (0 -> 1) matches preview added rules
        Page revisions = owner.page("/projects/" + p.project() + "/rules?tab=revisions&fromRev=0&toRev=1");
        assertThat(revisions.texts("/revDiff/added", "/title"))
                .containsExactlyInAnyOrder("Run tests first", "Document changes", "Third rule concurrently staged");

        // Publish tab now shows NO_CHANGE and disables publish button; posting returns 409 NO_CHANGE
        assertThat(owner.page("/projects/" + p.project() + "/rules?tab=publish").flag("/preview/noChange")).isTrue();
        owner.perform(owner.form("/projects/" + p.project() + "/rules/publish", Form.of(
                "expectedDraftRev", Long.toString(workRulesRead.findProjectSet(p.project()).draftRev()),
                "reason", "Attempt empty publish should fail"), csrf))
                .andExpect(status().isConflict());
    }

    /** What the owner types into the form of a new rule on the page of the set as it is now; the key of the form is not in it. */
    private MultiValueMap<String, String> newRule(String setCode) {
        return Form.of("action", "ADD", "expectedDraftRev", Long.toString(seeds.shownDraftRev(setCode)),
                "title", "Keep the build green", "level", "MUST", "phases", "GENERAL", "role", "ALL", "kindCode", "QUALITY",
                "sortOrder", "10", "body", "Fix a broken build before anything else.");
    }

    /** The owner on the page of the rules of a new project, with the form of a new rule and its key. */
    private record NewRule(Seeded project, Browser owner, String rules, String csrf, MultiValueMap<String, String> form) {

        ResultActions send() throws Exception {
            return owner.perform(owner.form(rules + "/drafts", form, csrf));
        }
    }

    private NewRule openNewRule() throws Exception {
        Seeded project = seeds.project();
        Browser owner = Browser.signedIn(mvc);
        String rules = "/projects/" + project.project() + "/rules";
        MultiValueMap<String, String> form = newRule(project.code());
        form.add("operationKey", UUID.randomUUID().toString());
        return new NewRule(project, owner, rules, owner.csrfOf(rules), form);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10077")
    @Test
    @DisplayName("the form of a new rule sent twice with its key stages one draft")
    void aNewRuleSentTwiceIsStagedOnce() throws Exception {
        NewRule rule = openNewRule();
        Seeded p = rule.project();
        rule.form().add("collect", "true");

        rule.send().andExpect(redirectedUrl(rule.rules() + "?tab=rules"));
        rule.send().andExpect(redirectedUrl(rule.rules() + "?tab=rules"));

        assertThat(workRulesRead.draftsOfSet(p.code())).extracting(DraftItemView::title)
                .containsExactly("Keep the build green");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10078")
    @Test
    @DisplayName("the form of a new rule sent without a key is refused and stages nothing; it comes back with what was typed and "
            + "with a key")
    void aNewRuleWithoutAKeyIsRefused() throws Exception {
        Seeded p = seeds.project();
        Browser owner = Browser.signedIn(mvc);
        String rules = "/projects/" + p.project() + "/rules";

        Page refused = Page.of(owner.perform(owner.form(rules + "/drafts", newRule(p.code()), owner.csrfOf(rules)))
                .andExpect(status().isBadRequest()));

        assertThat(workRulesRead.draftsOfSet(p.code())).isEmpty();
        assertThat(refused.text("/addDraft/title")).isEqualTo("Keep the build green");
        assertThat(refused.text("/addDraftKey")).matches(FORM_KEY);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10079")
    @Test
    @DisplayName("the forms that add, edit and retire a rule and the one that links a set carry a key each, on the page of a "
            + "project and of a shared set")
    void everyFormThatStagesADraftCarriesAKeyOfItsOwn() throws Exception {
        Seeded p = seeds.project();
        String shared = "KEY" + SEQ.incrementAndGet();
        workRuleSets.addSharedSet(shared, "Shared rules", TestOwners.OWNER);
        publishRule(p.code());
        publishRule(shared);
        Browser owner = Browser.signedIn(mvc);

        Page project = owner.page("/projects/" + p.project() + "/rules");
        assertThat(Stream.of(project.text("/addDraftKey"), project.text("/changeDraftKeys/" + p.code() + "-R-0001"),
                project.text("/retireDraftKeys/" + p.code() + "-R-0001"), project.text("/linkSetKey")).toList())
                .allSatisfy(key -> assertThat(key).matches(FORM_KEY)).doesNotHaveDuplicates();
        Page set = owner.page("/rule-sets/" + shared);
        assertThat(Stream.of(set.text("/addDraftKey"), set.text("/changeDraftKeys/" + shared + "-R-0001"),
                set.text("/retireDraftKeys/" + shared + "-R-0001")).toList())
                .allSatisfy(key -> assertThat(key).matches(FORM_KEY)).doesNotHaveDuplicates();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10080")
    @Test
    @DisplayName("the form that links a set, sent again after the set was unlinked, does not link it again")
    void aLinkSentAgainDoesNotUndoTheUnlink() throws Exception {
        Seeded p = seeds.project();
        String shared = "LNK" + SEQ.incrementAndGet();
        workRuleSets.addSharedSet(shared, "Shared rules", TestOwners.OWNER);
        Browser owner = Browser.signedIn(mvc);
        String rules = "/projects/" + p.project() + "/rules";
        String csrf = owner.csrfOf(rules);
        MultiValueMap<String, String> form = Form.of("setCode", shared, "operationKey", UUID.randomUUID().toString());

        owner.perform(owner.form(rules + "/sets/link", form, csrf)).andExpect(redirectedUrl(rules + "?tab=rules"));
        assertThat(workRulesRead.linkedSetsOfProject(p.project())).hasSize(1);
        workRuleSets.unlinkSharedSet(p.project(), shared, TestOwners.OWNER);
        owner.perform(owner.form(rules + "/sets/link", form, csrf)).andExpect(redirectedUrl(rules + "?tab=rules"));

        assertThat(workRulesRead.linkedSetsOfProject(p.project())).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10081")
    @Test
    @DisplayName("the form that takes the drafts back to a revision deletes no draft that was staged after its page was shown")
    void aRevertKeepsADraftThatItsPageDidNotShow() throws Exception {
        Seeded p = seeds.project();
        publishRule(p.code());
        Browser owner = Browser.signedIn(mvc);
        String rules = "/projects/" + p.project() + "/rules";
        String csrf = owner.csrfOf(rules);
        MultiValueMap<String, String> form = Form.of("revNo", "1", "expectedDraftRev",
                Long.toString(workRulesRead.findSet(p.code()).draftRev()));

        owner.perform(owner.form(rules + "/revert", form, csrf)).andExpect(redirectedUrl(rules + "?tab=publish"));
        seeds.stageDraft(p.code(), new DraftInput(null, WorkRuleDraftAction.ADD, "MUST", List.of("GENERAL"),
                "ALL", "QUALITY", null, null, null, 20, "Written since", "The body of the rule."));
        owner.perform(owner.form(rules + "/revert", form, csrf)).andExpect(status().isConflict());

        assertThat(workRulesRead.draftsOfSet(p.code())).extracting(DraftItemView::title)
                .containsExactlyInAnyOrder("Published rule", "Written since");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10364")
    @Test
    @DisplayName("the page of the proposals shows the projects that an approved rule applies to and the rule as it is now, and one approval applies it; on the page of the rules a rule is saved and applied, or gathered; a refused form comes back with its reason")
    void aRuleIsAppliedFromItsPage() throws Exception {
        NewRule rule = openNewRule();
        Seeded p = rule.project();
        Browser owner = rule.owner();
        String rules = rule.rules();
        MultiValueMap<String, String> form = rule.form();
        form.add("reason", "Short");

        Page refused = Page.of(rule.send().andExpect(status().isBadRequest()));
        assertThat(refused.text("/addDraft/reason")).isEqualTo("Short");
        assertThat(refused.fieldErrors()).containsOnlyKeys("ruleReason");
        assertThat(effectiveTitles(p)).isEmpty();
        form.set("reason", "The build was red for days");
        FlashMap applied = rule.send().andExpect(redirectedUrl(rules + "?tab=rules")).andReturn().getFlashMap();
        assertThat(applied.get("flashKey")).isEqualTo("rules.flash.published");
        rule.send().andExpect(redirectedUrl(rules + "?tab=rules"));
        assertThat(effectiveTitles(p)).as("the form sent again changes nothing").containsExactly("Keep the build green");
        assertThat(workRulesRead.draftsOfSet(p.code())).isEmpty();

        String proposer = "codex:wr-apply-" + SEQ.incrementAndGet();
        grants.grant(new GrantCommand(proposer, p.project(), List.of("rule_propose"), null, null), TestOwners.OWNER);
        String proposal = workRuleWrites.propose(proposer, new RuleProposeCommand(UUID.randomUUID().toString(), p.project(),
                p.code(), "CHANGE", p.code() + "-R-0001", "Keep every build green", "Fix it within the hour.", null, null, null,
                null, null, null, null, "The rule did not say how soon")).proposalId();
        Page page = owner.page(rules + "?tab=proposals");
        assertThat(page.texts("/preview/affectedProjects", "/projectId")).containsExactly(p.project());
        assertThat(page.text("/publishedRules/" + p.code() + "-R-0001/body")).isEqualTo("Fix a broken build before anything else.");
        assertThat(page.entry("/pendingProposals", "/proposalId", proposal).path("body").asString())
                .isEqualTo("Fix it within the hour.");
        assertThat(page.entry("/pendingProposals", "/proposalId", proposal).path("reason").asString())
                .isEqualTo("The rule did not say how soon");
        owner.perform(owner.form(rules + "/proposals/" + proposal + "/decide", Form.of("decision", "APPLY", "expectedVersion", "0",
                "expectedDraftRev", Long.toString(seeds.shownDraftRev(p.code())), "reason", "The rule did not say how soon"), rule.csrf()))
                .andExpect(redirectedUrl(rules + "?tab=proposals"));
        assertThat(effectiveTitles(p)).containsExactly("Keep every build green");
    }

    private List<String> effectiveTitles(Seeded p) {
        return workRulesRead.readRules(p.project(), null, null, true, null, "json", "en").rules().stream()
                .map(RuleItemView::title).toList();
    }

    private void publishRule(String setCode) {
        seeds.stageDraft(setCode, new DraftInput(null, WorkRuleDraftAction.ADD, "MUST", List.of("GENERAL"),
                "ALL", "QUALITY", null, null, null, 10, "Published rule", "The body of the rule."));
        workRulePublish.publishAsOwner(setCode, "Publish the rule of this set", null, TestOwners.OWNER);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7937")
    @Test
    @DisplayName("AC3 & AC4: proposal ACCEPT stages draft without bumping rev, REJECT requires reason, and a script in a proposal reaches the page as text only")
    void ac3And4_proposalsAndScriptSafety() throws Exception {
        Seeded p = seeds.project();
        String proposer = "codex:wr-prop-" + SEQ.incrementAndGet();
        grants.grant(new GrantCommand(proposer, p.project(), List.of("rule_propose"), null, null), TestOwners.OWNER);
        RuleSetView projectSet = workRulesRead.findProjectSet(p.project());

        String xssBody = "<script>window.__xss=1</script><img src=x onerror=\"window.__xss=2\">Plain line 2";
        var prop1 = workRuleWrites.propose(proposer,
                new RuleProposeCommand(UUID.randomUUID().toString(), p.project(), projectSet.setCode(), "ADD", null,
                        "XSS test <b>title</b>", xssBody, "MUST", List.of("GENERAL"), "ALL", "SECURITY", null, null,
                        null, "Proposal with raw HTML script payload"));
        var prop2 = workRuleWrites.propose(proposer,
                new RuleProposeCommand(UUID.randomUUID().toString(), p.project(), projectSet.setCode(), "ADD", null,
                        "Rejectable proposal", "Body for rejection test", "SHOULD", List.of("GENERAL"), "ALL", "DOCS",
                        null, null, null, "Reason for second proposal"));

        Browser owner = Browser.signedIn(mvc);
        String csrf = owner.csrfOf("/projects/" + p.project() + "/rules?tab=proposals");
        String proposalsHtml = owner.perform(owner.get("/projects/" + p.project() + "/rules?tab=proposals"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        // the markup stands in the data of the page as text, never as an element of the document
        assertThat(proposalsHtml).doesNotContain("<script>window.__xss=1", "<img src=x");
        assertThat(Page.ofDocument(proposalsHtml).entry("/pendingProposals", "/proposalId", prop1.proposalId()).path("body")
                .asString()).isEqualTo(xssBody);

        // ACCEPT stages draft without advancing project rules rev
        owner.perform(owner.form("/projects/" + p.project() + "/rules/proposals/" + prop1.proposalId() + "/decide",
                Form.of("decision", "ACCEPT", "expectedVersion", "0",
                        "expectedDraftRev", Long.toString(seeds.shownDraftRev(p.code())), "reason", "Accepting into staged draft"), csrf))
                .andExpect(redirectedUrl("/projects/" + p.project() + "/rules?tab=proposals"));
        assertThat(workRulesRead.readRules(p.project(), null, null, true, null, "json", "en").rulesRev())
                .isZero();
        assertThat(workRulesRead.draftsOfSet(projectSet.setCode())).hasSize(1);

        // REJECT without reason is refused (400), with 10+ char reason succeeds
        String decide = "/projects/" + p.project() + "/rules/proposals/" + prop2.proposalId() + "/decide";
        owner.perform(owner.form(decide,
                Form.of("decision", "REJECT", "expectedVersion", "0",
                        "expectedDraftRev", Long.toString(seeds.shownDraftRev(p.code())), "reason", "short"), csrf))
                .andExpect(status().isBadRequest());
        owner.perform(owner.form(decide,
                Form.of("decision", "REJECT", "expectedVersion", "0",
                        "expectedDraftRev", Long.toString(seeds.shownDraftRev(p.code())), "reason", "Out of scope for this project ruleset"), csrf))
                .andExpect(redirectedUrl("/projects/" + p.project() + "/rules?tab=proposals"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7938")
    @Test
    @DisplayName("AC5, AC6, AC10: shared set lifecycle, linked projects read-only view, shared-set proposals, and passkey re-auth for global toggle/publish")
    void ac5_6_10_sharedSetsAndGlobalPasskeyReauth() throws Exception {
        Seeded p1 = seeds.project();
        Seeded p2 = seeds.project();
        Browser owner = PasskeyCeremonies.signIn(mvc, TestPasskeys.OWNER);
        String csrf = owner.csrfOf("/rule-sets");
        String code = "SHR" + SEQ.incrementAndGet();

        // Create shared set
        owner.perform(owner.form("/rule-sets", Form.of("code", code, "name", "Shared Coding Standards"), csrf))
                .andExpect(redirectedUrl("/rule-sets"));

        // Add draft & publish on /rule-sets/{code} (non-global needs no re-auth)
        owner.perform(owner.form("/rule-sets/" + code + "/drafts", Form.of(
                "collect", "true", "action", "ADD", "operationKey", UUID.randomUUID().toString(),
                "expectedDraftRev", Long.toString(seeds.shownDraftRev(code)),
                "title", "No secrets in repo", "level", "MUST", "phases", "GENERAL",
                "role", "ALL", "kindCode", "SECURITY", "sortOrder", "10", "body", "Never commit credentials."), csrf))
                .andExpect(redirectedUrl("/rule-sets/" + code + "?tab=rules"));
        long draftRev = workRulesRead.findSet(code).draftRev();
        owner.perform(owner.form("/rule-sets/" + code + "/publish", Form.of(
                "expectedDraftRev", Long.toString(draftRev),
                "reason", "Initial publish of shared security rule set"), csrf))
                .andExpect(redirectedUrl("/rule-sets/" + code + "?tab=revisions"));

        // Link to p1 and p2
        owner.perform(owner.form("/projects/" + p1.project() + "/rules/sets/link", Form.of("setCode", code,
                "operationKey", UUID.randomUUID().toString()), csrf))
                .andExpect(redirectedUrl("/projects/" + p1.project() + "/rules?tab=rules"));
        owner.perform(owner.form("/projects/" + p2.project() + "/rules/sets/link", Form.of("setCode", code,
                "operationKey", UUID.randomUUID().toString()), csrf))
                .andExpect(redirectedUrl("/projects/" + p2.project() + "/rules?tab=rules"));

        assertThat(workRulesRead.readRules(p1.project(), null, null, true, null, "json", "en").rulesRev())
                .isEqualTo(1L);
        assertThat(workRulesRead.readRules(p2.project(), null, null, true, null, "json", "en").rulesRev())
                .isEqualTo(1L);

        // The project's page tells that the shared rule belongs to the shared set, not to the project
        Page p1Page = owner.page("/projects/" + p1.project() + "/rules");
        assertThat(p1Page.entry("/ruleGroups", "/setCode", code).path("projectOwned").booleanValue(true)).isFalse();
        assertThat(p1Page.entry("/ruleGroups", "/setCode", code).path("rules").valueStream()
                .map(rule -> rule.path("title").asString())).containsExactly("No secrets in repo");

        // Shared set proposal decided on /rule-sets/{code}
        String proposer = "codex:wr-shr-" + SEQ.incrementAndGet();
        grants.grant(new GrantCommand(proposer, p1.project(), List.of("rule_propose"), null, null), TestOwners.OWNER);
        var sharedProp = workRuleWrites.propose(proposer,
                new RuleProposeCommand(UUID.randomUUID().toString(), p1.project(), code, "ADD", null,
                        "Shared doc hint", "Link ADRs from specs.", "SHOULD", List.of("GENERAL"), "ALL", "DOCS", null,
                        null, null, "Helpful shared rule proposal"));
        owner.perform(owner.form("/rule-sets/" + code + "/proposals/" + sharedProp.proposalId() + "/decide",
                Form.of("decision", "ACCEPT", "expectedVersion", "0",
                        "expectedDraftRev", Long.toString(seeds.shownDraftRev(code)), "reason", "Accepting shared proposal"), csrf))
                .andExpect(redirectedUrl("/rule-sets/" + code + "?tab=proposals"));

        // Publish updated shared set -> BOTH linked projects advance together to rev 2
        long draftRev2 = workRulesRead.findSet(code).draftRev();
        owner.perform(owner.form("/rule-sets/" + code + "/publish", Form.of(
                "expectedDraftRev", Long.toString(draftRev2),
                "reason", "Publish second shared rule to both projects"), csrf))
                .andExpect(redirectedUrl("/rule-sets/" + code + "?tab=revisions"));
        assertThat(workRulesRead.readRules(p1.project(), null, null, true, null, "json", "en").rulesRev())
                .isEqualTo(2L);
        assertThat(workRulesRead.readRules(p2.project(), null, null, true, null, "json", "en").rulesRev())
                .isEqualTo(2L);

        // Unlink from p1 & p2 -> both bump to rev 3
        owner.perform(owner.form("/projects/" + p1.project() + "/rules/sets/unlink", Form.of("setCode", code), csrf))
                .andExpect(redirectedUrl("/projects/" + p1.project() + "/rules?tab=rules"));
        owner.perform(owner.form("/projects/" + p2.project() + "/rules/sets/unlink", Form.of("setCode", code), csrf))
                .andExpect(redirectedUrl("/projects/" + p2.project() + "/rules?tab=rules"));
        assertThat(workRulesRead.readRules(p1.project(), null, null, true, null, "json", "en").rulesRev())
                .isEqualTo(3L);
        assertThat(workRulesRead.readRules(p2.project(), null, null, true, null, "json", "en").rulesRev())
                .isEqualTo(3L);

        try {
            // AC6: Enable all_projects WITHOUT passkey re-auth -> 403 REAUTH_REQUIRED
            owner.perform(owner.form("/rule-sets/" + code + "/all-projects", Form.of(
                    "allProjects", "true", "version", shownVersion(code), "reason", "Promote shared security rules globally"), csrf))
                    .andExpect(status().isForbidden());
            assertThat(workRulesRead.findSet(code).allProjects()).isFalse();

            // Perform real WebAuthn passkey re-auth with TestPasskeys.OWNER -> toggle succeeds!
            performPasskeyReauth(owner, csrf);
            FlashMap toggleFlash = owner.perform(owner.form("/rule-sets/" + code + "/all-projects", Form.of(
                    "allProjects", "true", "version", shownVersion(code), "reason", "Promote shared security rules globally"), csrf))
                    .andExpect(redirectedUrl("/rule-sets/" + code)).andReturn().getFlashMap();
            assertThat(toggleFlash.get("flashKey")).isEqualTo("rules.flash.allProjectsOn");
            assertThat(workRulesRead.findSet(code).allProjects()).isTrue();

            // Stage a draft on global set and try publishing WITHOUT re-auth (proof was single-use!) -> 403 REAUTH_REQUIRED
            owner.perform(owner.form("/rule-sets/" + code + "/drafts", Form.of(
                    "collect", "true", "action", "ADD", "operationKey", UUID.randomUUID().toString(),
                    "expectedDraftRev", Long.toString(seeds.shownDraftRev(code)),
                    "title", "Global check rule", "level", "MUST", "phases", "GENERAL",
                    "role", "ALL", "kindCode", "SECURITY", "sortOrder", "30", "body", "Applies to every project."), csrf))
                    .andExpect(redirectedUrl("/rule-sets/" + code + "?tab=rules"));
            long globalDraftRev = workRulesRead.findSet(code).draftRev();
            owner.perform(owner.form("/rule-sets/" + code + "/publish", Form.of(
                    "expectedDraftRev", Long.toString(globalDraftRev),
                    "reason", "Global publish without fresh re-auth must fail"), csrf))
                    .andExpect(status().isForbidden());

            // Re-authenticate again with passkey -> global publish succeeds!
            performPasskeyReauth(owner, csrf);
            owner.perform(owner.form("/rule-sets/" + code + "/publish", Form.of(
                    "expectedDraftRev", Long.toString(globalDraftRev),
                    "reason", "Global publish after fresh passkey re-authentication"), csrf))
                    .andExpect(redirectedUrl("/rule-sets/" + code + "?tab=revisions"));

            // Clean up global set so it doesn't interfere with other tests in the shared schema: disable all_projects
            performPasskeyReauth(owner, csrf);
            owner.perform(owner.form("/rule-sets/" + code + "/all-projects", Form.of(
                    "allProjects", "false", "version", shownVersion(code), "reason", "Turn off global scope after test completes"), csrf))
                    .andExpect(redirectedUrl("/rule-sets/" + code));
            assertThat(workRulesRead.findSet(code).allProjects()).isFalse();
        } finally {
            // a set that stays global after a failure would apply to the projects of the other tests
            if (workRulesRead.findSet(code).allProjects()) {
                workRuleSets.setAllProjects(code, false, "The test of the set is over", TestOwners.OWNER);
            }
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7939")
    @Test
    @DisplayName("AC7 & AC8: rules_enforce=CHECK is refused while verification_required=N, and under CHECK the owner completes a task past an unchecked rule only with a reason: without one the task stays open, with one it completes with a warning and one audit record")
    void ac7And8_enforcementGuardAndOwnerCheckOverride() throws Exception {
        Seeded p = seeds.project();
        Browser owner = Browser.signedIn(mvc);
        String csrf = owner.csrfOf("/projects");

        // Turn verification_required OFF -> trying to set rules_enforce=CHECK via POST must fail
        seeds.setVerificationRequired(p, false);
        long ver = jdbc.sql("SELECT version FROM project WHERE id = :id").param("id", p.project())
                .query(Long.class).single();
        owner.perform(owner.form("/projects/edit", Form.of(
                "id", p.project(), "displayName", p.project(), "title", "Updated title",
                "active", "true", "version", Long.toString(ver),
                "attr_names", "rules_enforce", "attr_rules_enforce", "CHECK"), csrf))
                .andExpect(status().isBadRequest());

        Page projects = owner.page("/projects");
        assertThat(projects.entry("/projects", "/id", p.project()).path("verificationRequired").booleanValue(true)).isFalse();
        assertThat(projects.text("/minWorkRuleHookVersion")).isEqualTo(ProductVersion.current().major() + ".0.0");

        // Create task before turning CHECK on (so author does not need an ACK yet), then set verification_required=Y + CHECK
        String taskId = seeds.task(p, "Owner completion CHECK test");
        seeds.setVerificationRequired(p, true);
        RuleSetView projectSet = workRulesRead.findProjectSet(p.project());
        seeds.stageDraft(projectSet.setCode(), new DraftInput(null, WorkRuleDraftAction.ADD, "MUST",
                List.of("BEFORE_COMPLETE"), "ALL", "QUALITY", null, null, null, 10, "Verify check gate",
                "Every completion must pass this rule."));
        workRulePublish.publishAsOwner(projectSet.setCode(), "Publish CHECK rule for AC8", null, TestOwners.OWNER);
        long ver2 = jdbc.sql("SELECT version FROM project WHERE id = :id").param("id", p.project())
                .query(Long.class).single();
        owner.perform(owner.form("/projects/edit", Form.of(
                "id", p.project(), "displayName", p.project(), "title", "CHECK project",
                "active", "true", "version", Long.toString(ver2),
                "attr_names", "rules_enforce", "attr_rules_enforce", "CHECK"), csrf))
                .andExpect(redirectedUrl("/projects"));

        // The owner completes past an unchecked rule only with a reason, which the form asks for
        long taskVer = jdbc.sql("SELECT version FROM task WHERE id = :id").param("id", taskId)
                .query(Long.class).single();
        Page task = owner.page("/tasks/detail?id=" + taskId);
        assertThat(task.texts("/ruleCheckWarning/missing", "/title")).containsExactly("Verify check gate");
        assertThat(task.text("/ruleCheckCompletion")).isEqualTo("COMPLETED");

        var unexplained = Form.of(
                "id", taskId, "version", Long.toString(taskVer), "to", "COMPLETED",
                "reason", "Owner completing task despite unchecked MUST rule",
                "verificationWaivedReason", "Owner direct sign-off waiver",
                "operationKey", UUID.randomUUID().toString());
        Page refused = Page.of(owner.perform(owner.form("/tasks/status", unexplained, csrf)));
        assertThat(refused.text("/formErrorCode")).isEqualTo("RULES_UNCHECKED");
        assertThat(refused.text("/statusForm/verificationWaivedReason")).isEqualTo("Owner direct sign-off waiver");
        assertThat(jdbc.sql("SELECT state FROM task WHERE id = :id").param("id", taskId).query(String.class).single())
                .isNotEqualTo("COMPLETED");

        FlashMap statusFlash = owner.perform(owner.form("/tasks/status", Form.of(
                "id", taskId, "version", Long.toString(taskVer), "to", "COMPLETED",
                "reason", "Owner completing task despite unchecked MUST rule",
                "verificationWaivedReason", "Owner direct sign-off waiver",
                "rulesWaivedReason", "The rule does not hold for this work",
                "operationKey", UUID.randomUUID().toString()), csrf))
                .andExpect(status().is3xxRedirection()).andReturn().getFlashMap();
        assertThat(statusFlash.get("flashKey")).isEqualTo("status.changed");
        assertThat(statusFlash.get("flashWarningKey")).isEqualTo("status.rulesUncheckedWarning");

        Integer overrideAudits = jdbc.sql(
                "SELECT COUNT(*) FROM owner_audit WHERE operation = 'RULE_GATE_OVERRIDE' AND subject = :id")
                .param("id", taskId).query(Integer.class).single();
        assertThat(overrideAudits).isEqualTo(1);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7940")
    @Test
    @DisplayName("AC11: delegated publish badge, proposal decider, Owner decision/Stale proposal badges, and revert drafts confirmation count")
    void ac11_delegatedPublishRevisionsBadgesAndRevert() throws Exception {
        Seeded p = seeds.project();
        RuleSetView projectSet = workRulesRead.findProjectSet(p.project());
        String proposer = "codex:wr-del-p-" + SEQ.incrementAndGet();
        String publisher = "codex:wr-del-pub-" + SEQ.incrementAndGet();
        grants.grant(new GrantCommand(proposer, p.project(), List.of("rule_propose"), null, null), TestOwners.OWNER);
        grants.grant(new GrantCommand(publisher, p.project(), List.of("rule_publish"), null, null), TestOwners.OWNER);

        // Proposer submits rule -> delegated publisher decides & publishes -> rev 1 (delegated=1)
        var prop = workRuleWrites.propose(proposer,
                new RuleProposeCommand(UUID.randomUUID().toString(), p.project(), projectSet.setCode(), "ADD", null,
                        "Delegated initial rule", "Body v1", "MUST", List.of("GENERAL"), "ALL", "PROCESS", null, null,
                        null, "Initial delegated rule proposal"));
        workRuleWrites.decide(publisher,
                new RuleDecideCommand(UUID.randomUUID().toString(), p.project(), prop.proposalId(), "ACCEPT",
                        "Delegated reviewer accepting rule", 0L));
        long draftRev1 = workRulesRead.findProjectSet(p.project()).draftRev();
        workRuleWrites.publish(publisher,
                new RulesPublishCommand(UUID.randomUUID().toString(), p.project(), draftRev1,
                        "Delegated publish rev 1"));

        String rule1Id = projectSet.setCode() + "-R-0001";
        // Create a stale proposal (based on v1) AND advance rule1 to v2 so proposal becomes stale
        var staleProp = workRuleWrites.propose(proposer,
                new RuleProposeCommand(UUID.randomUUID().toString(), p.project(), projectSet.setCode(), "CHANGE",
                        rule1Id, "Stale update title", "Stale update body", "MUST", List.of("GENERAL"), "ALL",
                        "PROCESS", null, null, null, "Proposing edit against v1"));
        seeds.stageDraft(projectSet.setCode(), new DraftInput(rule1Id, WorkRuleDraftAction.CHANGE,
                "MUST", List.of("GENERAL"), "ALL", "PROCESS", null, null, null, 10, "Delegated initial rule v2",
                "Body v2"));
        workRulePublish.publishAsOwner(projectSet.setCode(), "Owner update creating rev 2", null, TestOwners.OWNER);

        // Also stage 2 pending drafts before revert so confirm text displays exact count "2"
        seeds.stageDraft(projectSet.setCode(), new DraftInput(null, WorkRuleDraftAction.ADD, "SHOULD",
                List.of("GENERAL"), "ALL", "DOCS", null, null, null, 20, "Pending draft A", "Body A"));
        seeds.stageDraft(projectSet.setCode(), new DraftInput(null, WorkRuleDraftAction.ADD, "SHOULD",
                List.of("GENERAL"), "ALL", "DOCS", null, null, null, 30, "Pending draft B", "Body B"));

        // Also create an external shared rule + proposal overriding it to verify "Owner decision" badge
        Browser owner = Browser.signedIn(mvc);
        String csrf = owner.csrfOf("/rule-sets");
        String extCode = "EXT" + SEQ.incrementAndGet();
        owner.perform(owner.form("/rule-sets", Form.of("code", extCode, "name", "External Set"), csrf))
                .andExpect(redirectedUrl("/rule-sets"));
        seeds.stageDraft(extCode, new DraftInput(null, WorkRuleDraftAction.ADD, "MUST",
                List.of("GENERAL"), "ALL", "PROCESS", null, null, null, 10, "External base rule", "Ext body"));
        workRulePublish.publishAsOwner(extCode, "Publish external base rule", null, TestOwners.OWNER);
        owner.perform(owner.form("/projects/" + p.project() + "/rules/sets/link", Form.of("setCode", extCode,
                "operationKey", UUID.randomUUID().toString()), csrf))
                .andExpect(redirectedUrl("/projects/" + p.project() + "/rules?tab=rules"));
        workRuleWrites.propose(proposer,
                new RuleProposeCommand(UUID.randomUUID().toString(), p.project(), projectSet.setCode(), "ADD", null,
                        "Override external rule", "Override body", "MUST", List.of("GENERAL"), "ALL", "PROCESS", null,
                        null, extCode + "-R-0001", "Overriding external shared rule"));

        Page revisions = owner.page("/projects/" + p.project() + "/rules?tab=revisions");
        assertThat(revisions.entry("/revisions", "/publishedBy", publisher).path("delegated").booleanValue(false)).isTrue();
        assertThat(revisions.at("/draftCount").asInt()).isEqualTo(2);

        Page proposals = owner.page("/projects/" + p.project() + "/rules?tab=proposals");
        assertThat(proposals.entry("/pendingProposals", "/proposalId", staleProp.proposalId()).path("stale").booleanValue(false))
                .isTrue();
        assertThat(proposals.at("/pendingProposals").valueStream()
                .filter(proposal -> proposal.path("ownerOnlyOverride").booleanValue(false))
                .map(proposal -> proposal.path("title").asString())).containsExactly("Override external rule");
        assertThat(proposals.texts("/decidedProposals", "/decidedBy")).containsExactly(publisher);

        assertThat(owner.page("/projects/" + p.project() + "/rules?tab=publish").flag("/hasLiveRulePublishGrant")).isTrue();

        // Owner reverts drafts to rev 1 -> deletes 2 prior drafts, stages 1 CHANGE restoring rev 1
        owner.perform(owner.form("/projects/" + p.project() + "/rules/revert", Form.of("revNo", "1", "expectedDraftRev",
                Long.toString(workRulesRead.findSet(projectSet.setCode()).draftRev())), csrf))
                .andExpect(redirectedUrl("/projects/" + p.project() + "/rules?tab=publish"));
        assertThat(workRulesRead.draftsOfSet(projectSet.setCode())).hasSize(1);
    }

    /** Re-authenticates {@code browser} with the passkey of the owner. */
    private void performPasskeyReauth(Browser browser, String csrf) throws Exception {
        MvcResult options = browser.perform(PasskeyCeremonies.post(browser, "/reauth/passkey/options", csrf, null))
                .andExpect(status().isOk()).andReturn();
        String challenge = JsonPath.read(options.getResponse().getContentAsString(), "$.challenge");
        SoftwarePasskey.Assertion assertion = TestPasskeys.OWNER.assertion(challenge, TestPasskeys.RP_ID, TestPasskeys.ORIGIN);
        browser.perform(PasskeyCeremonies.post(browser, "/reauth/passkey/verify", csrf,
                PasskeyCeremonies.loginBody(assertion)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.verified").value(true));
    }

    /** The version of the set as the open page holds it. */
    private String shownVersion(String code) {
        return Long.toString(workRulesRead.findSet(code).version());
    }
}
