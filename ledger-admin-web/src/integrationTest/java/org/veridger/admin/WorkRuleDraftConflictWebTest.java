// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.admin.support.AdminTest;
import org.veridger.admin.support.Browser;
import org.veridger.admin.support.Page;
import org.veridger.admin.support.Browser.Form;
import org.veridger.admin.support.Seeds;
import org.veridger.admin.support.Seeds.Seeded;
import org.veridger.application.admin.GrantService;
import org.veridger.application.admin.GrantService.GrantCommand;
import org.veridger.application.workrule.WorkRuleModels.DraftInput;
import org.veridger.application.workrule.WorkRuleModels.DraftItemView;
import org.veridger.application.workrule.WorkRuleModels.ProposalView;
import org.veridger.application.workrule.WorkRulePublishService;
import org.veridger.application.workrule.WorkRuleReadService;
import org.veridger.application.workrule.WorkRuleSetService;
import org.veridger.application.write.RuleProposeCommand;
import org.veridger.application.write.WorkRuleWriteService;
import org.veridger.domain.workrule.WorkRuleDraftAction;
import org.veridger.domain.workrule.WorkRuleProposalState;
import org.veridger.testing.TestOwners;

/**
 * The rule pages of a project and of a shared set send the state of the drafts that they showed, and a refused form keeps the
 * one it sent, so that sending it again does not replace what somebody else staged.
 */
@VeridgerKind("INT")
@AdminTest
@RequiredArgsConstructor
class WorkRuleDraftConflictWebTest {

    private static final AtomicInteger SEQ = new AtomicInteger();
    private static final String REASON = "Publish the rule of this set";
    /** The form that accepts a proposal, without the state of the drafts that its page showed. */
    private static final MultiValueMap<String, String> ACCEPT = Form.of("decision", "ACCEPT", "expectedVersion", "0", "reason",
            "Accept the better text");

    private final MockMvc mvc;
    private final Seeds seeds;
    private final WorkRuleReadService read;
    private final WorkRulePublishService publish;
    private final WorkRuleSetService sets;
    private final WorkRuleWriteService writes;
    private final GrantService grants;

    /** The page that the rules of a set are edited on. */
    enum Kind {
        PROJECT, SHARED
    }

    /** A set with one published rule, and the address of its page. */
    private record RuleSet(String projectId, String code, String page, String ruleId) {
    }

    private RuleSet ruleSet(Kind kind) {
        Seeded project = seeds.project();
        String code = project.code();
        String page = "/projects/" + project.project() + "/rules";
        if (kind == Kind.SHARED) {
            code = "CFL" + SEQ.incrementAndGet();
            page = "/rule-sets/" + code;
            sets.addSharedSet(code, "Shared rules", TestOwners.OWNER);
            sets.linkSharedSet(project.project(), code, 10, TestOwners.OWNER);
        }
        String ruleId = seeds.stageDraft(code, draft(null, WorkRuleDraftAction.ADD, "Published")).ruleId();
        publish.publishAsOwner(code, REASON, null, TestOwners.OWNER);
        return new RuleSet(project.project(), code, page, ruleId);
    }

    private static DraftInput draft(@Nullable String ruleId, WorkRuleDraftAction action, String title) {
        return new DraftInput(ruleId, action, "MUST", List.of("GENERAL"), "ALL", "PROCESS", null, null, null, 10, title,
                "The body of the rule.");
    }

    private static MultiValueMap<String, String> changeForm(RuleSet set) {
        return Form.of("collect", "true", "action", "CHANGE", "operationKey", UUID.randomUUID().toString(), "ruleId", set.ruleId(),
                "title", "From the old page", "level", "MUST", "phases", "GENERAL", "role", "ALL", "kindCode", "PROCESS",
                "sortOrder", "10", "body", "The body of the rule.");
    }

    private static MultiValueMap<String, String> with(MultiValueMap<String, String> form, String name, String value) {
        MultiValueMap<String, String> sent = new LinkedMultiValueMap<>(form);
        sent.set(name, value);
        return sent;
    }

    /** The state of the drafts that the forms of a page send. */
    private static String shownRev(Page page) {
        return Objects.requireNonNull(page.text("/draftRev"), "the drafts that the page shows");
    }

    private List<String> draftTitles(RuleSet set) {
        return read.draftsOfSet(set.code()).stream().map(DraftItemView::title).toList();
    }

    /** The page that comes back when a form of a page that is outdated is sent, with the form as it was. */
    private Page refusedAsOutdated(Browser owner, String address, MultiValueMap<String, String> form, String csrf, String shown)
            throws Exception {
        Page refused = Page.of(owner.perform(owner.form(address, form, csrf)).andExpect(status().isConflict()));
        assertThat(shownRev(refused)).as("what the forms that came back send").isEqualTo(shown);
        assertThat(refused.refusal()).isEqualTo("The content changed after you opened this page, so nothing was saved. Load the "
                + "latest content, check it and try again. Copy any text that you want to keep first.");
        assertThat(refused.flag("/formOutdated")).as("the page offers to be loaded anew").isTrue();
        return refused;
    }

    /** Sends a form of the page that was open before "Staged since" was staged, and the one that came back once more. */
    private void assertRefusedTwice(Browser owner, RuleSet set, String address, MultiValueMap<String, String> form,
            String shown) throws Exception {
        String csrf = owner.csrfOf(set.page());
        Page refused = refusedAsOutdated(owner, address, with(form, "expectedDraftRev", shown), csrf, shown);
        owner.perform(owner.form(address, with(with(form, "expectedDraftRev", shownRev(refused)), "operationKey",
                UUID.randomUUID().toString()), csrf)).andExpect(status().isConflict());
        assertThat(draftTitles(set)).containsExactly("Staged since");

        owner.perform(owner.form(address, form, csrf)).andExpect(status().isBadRequest());
        assertThat(draftTitles(set)).as("after the form without the state it showed").containsExactly("Staged since");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10122")
    @ParameterizedTest
    @EnumSource(Kind.class)
    @DisplayName("An edit from a page that does not show the draft staged since is refused with 409, comes back with the state it sent and is refused again; without that state it is refused with 400, and the page loaded anew saves it")
    void aSaveFromAnOldPageIsRefused(Kind kind) throws Exception {
        RuleSet set = ruleSet(kind);
        Browser owner = Browser.signedIn(mvc);
        String shown = shownRev(owner.page(set.page()));
        seeds.stageDraft(set.code(), draft(set.ruleId(), WorkRuleDraftAction.CHANGE, "Staged since"));
        String address = set.page() + "/drafts";
        MultiValueMap<String, String> form = changeForm(set);

        assertRefusedTwice(owner, set, address, form, shown);

        String now = shownRev(owner.page(set.page()));
        assertThat(now).isNotEqualTo(shown);
        owner.perform(owner.form(address, with(form, "expectedDraftRev", now), owner.csrfOf(set.page())))
                .andExpect(redirectedUrl(set.page() + "?tab=rules"));
        assertThat(draftTitles(set)).containsExactly("From the old page");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10244")
    @ParameterizedTest
    @EnumSource(Kind.class)
    @DisplayName("An edit of a rule that is refused for a wrong value comes back open in the form of that rule with what was typed, and the form of a new rule stays empty; corrected and sent again from there, it stages a change of the rule and no new rule")
    void aRefusedEditComesBackInTheFormOfItsRule(Kind kind) throws Exception {
        RuleSet set = ruleSet(kind);
        Browser owner = Browser.signedIn(mvc);
        String shown = shownRev(owner.page(set.page()));
        String csrf = owner.csrfOf(set.page());
        MultiValueMap<String, String> form = with(changeForm(set), "expectedDraftRev", shown);

        Page refused = Page.of(owner.perform(owner.form(set.page() + "/drafts", with(form, "level", "NONE"), csrf))
                .andExpect(status().isBadRequest()));

        assertThat(refused.text("/changeDraft/ruleId")).isEqualTo(set.ruleId());
        assertThat(refused.text("/changeDraft/title")).isEqualTo("From the old page");
        assertThat(refused.text("/changeDraftKeys/" + set.ruleId())).isEqualTo(form.getFirst("operationKey"));
        assertThat(refused.refusal()).isNotBlank();
        assertThat(refused.fieldErrors()).containsOnlyKeys("level");
        assertThat(refused.at("/addDraft").isMissingNode()).as("the form of a new rule stays empty").isTrue();
        owner.perform(owner.form(set.page() + "/drafts", form, csrf)).andExpect(redirectedUrl(set.page() + "?tab=rules"));
        assertThat(read.draftsOfSet(set.code())).singleElement().satisfies(staged -> {
            assertThat(staged.action()).isEqualTo(WorkRuleDraftAction.CHANGE);
            assertThat(staged.ruleId()).isEqualTo(set.ruleId());
        });
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10245")
    @ParameterizedTest
    @EnumSource(Kind.class)
    @DisplayName("A decision on a proposal that is refused for a note that is too short keeps the note in the form that sent it, not in the other form of the proposal")
    void aRefusedDecisionKeepsItsNote(Kind kind) throws Exception {
        RuleSet set = ruleSet(kind);
        String proposal = proposal(set);
        Browser owner = Browser.signedIn(mvc);
        String proposals = set.page() + "?tab=proposals";
        String shown = shownRev(owner.page(proposals));

        for (String decision : List.of("ACCEPT", "REJECT")) {
            Page refused = Page.of(owner.perform(owner.form(set.page() + "/proposals/" + proposal + "/decide",
                    Form.of("decision", decision, "expectedVersion", "0", "reason", "Short", "expectedDraftRev", shown),
                    owner.csrfOf(proposals))).andExpect(status().isBadRequest()));

            // the page tells which of the two forms of the proposal sent the note
            assertThat(refused.text("/refusedDecision/proposalId")).isEqualTo(proposal);
            assertThat(refused.text("/refusedDecision/decision")).isEqualTo(decision);
            assertThat(refused.text("/refusedDecision/reason")).isEqualTo("Short");
            assertThat(refused.refusal()).isEqualTo("Some entries need a change. Check the marked fields below.");
            assertThat(refused.fieldErrors()).containsExactly(Map.entry("decisionReason", "Use 10 to 1000 characters."));
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10282")
    @Test
    @DisplayName("A refused form of the settings of a shared set (a name of spaces, a reason that is too short) says that the "
            + "settings were refused; a refused rule does not")
    void aRefusedSettingComesBackOpen() throws Exception {
        RuleSet set = ruleSet(Kind.SHARED);
        Browser owner = Browser.signedIn(mvc);
        Page opened = owner.page(set.page());
        assertThat(opened.flag("/settingsRefused")).isFalse();

        Page renamed = refusedForm(owner, set, "/rename",
                Form.of("name", "  ", "shown", Objects.requireNonNull(opened.text("/renameSetForm/shown"))));
        assertThat(renamed.flag("/settingsRefused")).isTrue();
        assertThat(renamed.fieldErrors()).containsExactly(Map.entry("setName", "Enter a value."));
        Page toggled = refusedForm(owner, set, "/all-projects",
                Form.of("allProjects", "true", "version", "0", "reason", "Short"));
        assertThat(toggled.flag("/settingsRefused")).isTrue();
        assertThat(toggled.text("/toggleReason")).isEqualTo("Short");
        Page rule = refusedForm(owner, set, "/drafts", with(with(changeForm(set), "level", "NONE"),
                "expectedDraftRev", Long.toString(seeds.shownDraftRev(set.code()))));
        assertThat(rule.flag("/settingsRefused")).isFalse();
    }

    private static Page refusedForm(Browser owner, RuleSet set, String form, MultiValueMap<String, String> fields) throws Exception {
        return Page.of(owner.perform(owner.form(set.page() + form, fields, owner.csrfOf(set.page())))
                .andExpect(status().is4xxClientError()));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10123")
    @ParameterizedTest
    @EnumSource(Kind.class)
    @DisplayName("A discard from a page that shows an earlier text of the draft is refused with 409, comes back with the state it sent and is refused again; without that state it is refused with 400, and the page loaded anew discards the draft")
    void aDiscardFromAnOldPageIsRefused(Kind kind) throws Exception {
        RuleSet set = ruleSet(kind);
        seeds.stageDraft(set.code(), draft(set.ruleId(), WorkRuleDraftAction.CHANGE, "Shown on the page"));
        Browser owner = Browser.signedIn(mvc);
        String shown = shownRev(owner.page(set.page()));
        seeds.stageDraft(set.code(), draft(set.ruleId(), WorkRuleDraftAction.CHANGE, "Staged since"));
        String address = set.page() + "/drafts/delete";
        MultiValueMap<String, String> form = Form.of("ruleId", set.ruleId());

        assertRefusedTwice(owner, set, address, form, shown);

        String now = shownRev(owner.page(set.page()));
        owner.perform(owner.form(address, with(form, "expectedDraftRev", now), owner.csrfOf(set.page())))
                .andExpect(redirectedUrl(set.page() + "?tab=rules"));
        assertThat(draftTitles(set)).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10124")
    @ParameterizedTest
    @EnumSource(Kind.class)
    @DisplayName("A publication that does not say which drafts its page showed is refused with 400 and publishes nothing")
    void aPublicationWithoutTheShownDraftsIsRefused(Kind kind) throws Exception {
        RuleSet set = ruleSet(kind);
        seeds.stageDraft(set.code(), draft(set.ruleId(), WorkRuleDraftAction.CHANGE, "Not seen"));
        Browser owner = Browser.signedIn(mvc);

        owner.perform(owner.form(set.page() + "/publish", Form.of("reason", REASON), owner.csrfOf(set.page())))
                .andExpect(status().isBadRequest());

        assertThat(draftTitles(set)).containsExactly("Not seen");
        assertThat(read.findSet(set.code()).latestRevNo()).isEqualTo(1L);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10265")
    @ParameterizedTest
    @EnumSource(Kind.class)
    @DisplayName("Setting the drafts back to a revision and publishing them from a page that does not show the draft staged since are "
            + "refused with 409, come back with the state they sent and are refused again, and the draft stays; the page loaded anew "
            + "does it")
    void aRevertAndAPublicationFromAnOldPageAreRefused(Kind kind) throws Exception {
        for (String tab : List.of("revisions", "publish")) {
            RuleSet set = ruleSet(kind);
            Browser owner = Browser.signedIn(mvc);
            boolean revert = "revisions".equals(tab);
            String page = set.page() + "?tab=" + tab;
            String shown = shownRev(owner.page(page));
            seeds.stageDraft(set.code(), draft(set.ruleId(), WorkRuleDraftAction.CHANGE, "Staged since"));
            String address = set.page() + (revert ? "/revert" : "/publish");
            MultiValueMap<String, String> form = revert ? Form.of("revNo", "1") : Form.of("reason", REASON);

            assertRefusedTwice(owner, set, address, form, shown);
            assertThat(read.findSet(set.code()).latestRevNo()).as("the published revision").isEqualTo(1L);

            String now = shownRev(owner.page(page));
            owner.perform(owner.form(address, with(form, "expectedDraftRev", now), owner.csrfOf(set.page())))
                    .andExpect(redirectedUrl(set.page() + "?tab=" + (revert ? "publish" : "revisions")));
            assertThat(draftTitles(set)).as("the drafts that restore the revision, or none after a publication")
                    .isEqualTo(revert ? List.of("Published") : List.of());
            assertThat(read.findSet(set.code()).latestRevNo()).isEqualTo(revert ? 1L : 2L);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10266")
    @ParameterizedTest
    @EnumSource(Kind.class)
    @DisplayName("A decision on a proposal sent to the address of another project or shared set finds no proposal there and leaves it "
            + "pending")
    void aProposalIsDecidedOnlyAtItsOwnSet(Kind kind) throws Exception {
        RuleSet set = ruleSet(kind);
        RuleSet other = ruleSet(kind);
        String proposal = proposal(set);
        Browser owner = Browser.signedIn(mvc);
        String csrf = owner.csrfOf(other.page());

        for (String decision : List.of("ACCEPT", "REJECT")) {
            owner.perform(owner.form(other.page() + "/proposals/" + proposal + "/decide", Form.of("decision", decision,
                    "expectedVersion", "0", "reason", "Decided at the wrong address", "expectedDraftRev",
                    Long.toString(seeds.shownDraftRev(set.code()))), csrf)).andExpect(status().isNotFound());
        }

        assertThat(read.proposalsOfSet(set.code(), null)).extracting(ProposalView::state)
                .containsExactly(WorkRuleProposalState.PENDING);
        assertThat(draftTitles(set)).isEmpty();
    }

    /** A pending proposal of a session to change the rule of the set. */
    private String proposal(RuleSet set) {
        String proposer = "codex:cfl-" + SEQ.incrementAndGet();
        grants.grant(new GrantCommand(proposer, set.projectId(), List.of("rule_propose"), null, null), TestOwners.OWNER);
        return writes.propose(proposer, new RuleProposeCommand(UUID.randomUUID().toString(), set.projectId(),
                set.code(), "CHANGE", set.ruleId(), "Proposed", "The proposed body.", "MUST", List.of("GENERAL"), "ALL",
                "PROCESS", null, null, null, "A better text for this rule")).proposalId();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10126")
    @ParameterizedTest
    @EnumSource(Kind.class)
    @DisplayName("Accepting a proposal from a page that was opened before the drafts were published is refused with 409, comes back with the state it sent and leaves the proposal pending; without that state it is refused with 400, and the page loaded anew accepts it")
    void anAcceptFromAnOldPageIsRefused(Kind kind) throws Exception {
        RuleSet set = ruleSet(kind);
        String decide = set.page() + "/proposals/" + proposal(set) + "/decide";
        seeds.stageDraft(set.code(), draft(set.ruleId(), WorkRuleDraftAction.CHANGE, "Published since"));
        Browser owner = Browser.signedIn(mvc);
        String proposals = set.page() + "?tab=proposals";
        String shown = shownRev(owner.page(proposals));
        publish.publishAsOwner(set.code(), REASON, null, TestOwners.OWNER);
        String csrf = owner.csrfOf(proposals);

        refusedAsOutdated(owner, decide, with(ACCEPT, "expectedDraftRev", shown), csrf, shown);
        owner.perform(owner.form(decide, ACCEPT, csrf)).andExpect(status().isBadRequest());
        assertThat(draftTitles(set)).isEmpty();
        assertThat(read.proposalsOfSet(set.code(), null)).extracting(ProposalView::state)
                .containsExactly(WorkRuleProposalState.PENDING);

        String now = shownRev(owner.page(proposals));
        owner.perform(owner.form(decide, with(ACCEPT, "expectedDraftRev", now), csrf)).andExpect(redirectedUrl(proposals));
        assertThat(draftTitles(set)).containsExactly("Proposed");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10125")
    @ParameterizedTest
    @EnumSource(Kind.class)
    @DisplayName("Accepting a proposal for a rule that has a draft is refused with 409: the page says to publish or discard the draft and leads to it, the draft stays and the proposal stays pending")
    void anAcceptedProposalDoesNotReplaceADraft(Kind kind) throws Exception {
        RuleSet set = ruleSet(kind);
        String proposal = proposal(set);
        seeds.stageDraft(set.code(), draft(set.ruleId(), WorkRuleDraftAction.CHANGE, "Staged since"));
        Browser owner = Browser.signedIn(mvc);

        Page refused = Page.of(owner.perform(owner.form(set.page() + "/proposals/" + proposal + "/decide",
                with(ACCEPT, "expectedDraftRev", Long.toString(seeds.shownDraftRev(set.code()))), owner.csrfOf(set.page())))
                .andExpect(status().isConflict()));

        assertThat(refused.refusal()).contains("Rule " + set.ruleId() + " already has a staged draft",
                "Publish or discard that draft, then accept the proposal again.");
        // the code from which the page makes the link to the drafts
        assertThat(refused.text("/formErrorCode")).isEqualTo("DRAFT_EXISTS");
        assertThat(draftTitles(set)).containsExactly("Staged since");
        assertThat(read.proposalsOfSet(set.code(), null)).extracting(ProposalView::state)
                .containsExactly(WorkRuleProposalState.PENDING);
    }
}
