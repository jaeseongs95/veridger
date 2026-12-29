// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;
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
    private static final Pattern SHOWN_REV = Pattern.compile("name=\"expectedDraftRev\" value=\"([^\"]*)\"");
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

    private static List<String> shownRevs(String html) {
        return SHOWN_REV.matcher(html).results().map(found -> found.group(1)).distinct().toList();
    }

    private static String page(Browser owner, String address) throws Exception {
        return owner.perform(owner.get(address)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
    }

    private List<String> draftTitles(RuleSet set) {
        return read.draftsOfSet(set.code()).stream().map(DraftItemView::title).toList();
    }

    /** Sends a form of the page that was open before "Staged since" was staged, and the one that came back once more. */
    private void assertRefusedTwice(Browser owner, RuleSet set, String address, MultiValueMap<String, String> form,
            String tab, String shown) throws Exception {
        String csrf = owner.csrfOf(set.page());
        String refused = owner.perform(owner.form(address, with(form, "expectedDraftRev", shown), csrf))
                .andExpect(status().isConflict()).andReturn().getResponse().getContentAsString();

        assertThat(shownRevs(refused)).as("what the forms that came back send").containsExactly(shown);
        assertThat(refused).contains("publish".equals(tab)
                ? "The drafts changed after you opened this preview, so nothing was published."
                : "The content changed after you opened this page, so nothing was saved.")
                .containsPattern("<a [^>]*href=\"" + Pattern.quote(set.page())
                        + "\\?tab=" + tab + "\" data-spa-bypass=\"true\">Load latest</a>");
        owner.perform(owner.form(address, with(with(form, "expectedDraftRev", shownRevs(refused).getFirst()), "operationKey",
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
        String shown = shownRevs(page(owner, set.page())).getFirst();
        seeds.stageDraft(set.code(), draft(set.ruleId(), WorkRuleDraftAction.CHANGE, "Staged since"));
        String address = set.page() + "/drafts";
        MultiValueMap<String, String> form = changeForm(set);

        assertRefusedTwice(owner, set, address, form, "rules", shown);

        List<String> now = shownRevs(page(owner, set.page()));
        assertThat(now).hasSize(1).doesNotContain(shown);
        owner.perform(owner.form(address, with(form, "expectedDraftRev", now.getFirst()), owner.csrfOf(set.page())))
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
        String shown = shownRevs(page(owner, set.page())).getFirst();
        String csrf = owner.csrfOf(set.page());
        MultiValueMap<String, String> form = with(changeForm(set), "expectedDraftRev", shown);

        String refused = owner.perform(owner.form(set.page() + "/drafts", with(form, "level", "NONE"), csrf))
                .andExpect(status().isBadRequest()).andReturn().getResponse().getContentAsString();

        String edit = around(refused, "id=\"edit-title-" + set.ruleId() + "\"");
        assertThat(edit).contains("<details class=\"disclosure\" open=\"open\">", "name=\"action\" value=\"CHANGE\"",
                "name=\"operationKey\" value=\"" + form.getFirst("operationKey") + "\"", "value=\"From the old page\"", "data-refusal");
        assertThat(around(refused, "id=\"new-rule-title\"")).contains("<details class=\"disclosure\">")
                .doesNotContain("From the old page", "data-refusal");
        owner.perform(owner.form(set.page() + "/drafts", form, csrf)).andExpect(redirectedUrl(set.page() + "?tab=rules"));
        assertThat(read.draftsOfSet(set.code())).singleElement().satisfies(staged -> {
            assertThat(staged.action()).isEqualTo(WorkRuleDraftAction.CHANGE);
            assertThat(staged.ruleId()).isEqualTo(set.ruleId());
        });
    }

    /** The folded part of the page that holds {@code input}. */
    private static String around(String html, String input) {
        int at = html.indexOf(input);
        assertThat(at).as(input).isPositive();
        return html.substring(html.lastIndexOf("<details", at), html.indexOf("</details>", at));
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
        String shown = shownRevs(page(owner, proposals)).getFirst();

        for (String decision : List.of("ACCEPT", "REJECT")) {
            String refused = owner.perform(owner.form(set.page() + "/proposals/" + proposal + "/decide",
                    Form.of("decision", decision, "expectedVersion", "0", "reason", "Short", "expectedDraftRev", shown),
                    owner.csrfOf(proposals))).andExpect(status().isBadRequest()).andReturn().getResponse().getContentAsString();

            String sender = decision.toLowerCase(Locale.ROOT) + "-reason-" + proposal;
            boolean approval = "ACCEPT".equals(decision);
            assertThat(refused).containsPattern(approval ? "<textarea id=\"" + sender + "\"[^>]*>Short</textarea>"
                    : "<input id=\"" + sender + "\"[^>]* value=\"Short\"").containsOnlyOnce(approval ? ">Short<" : "value=\"Short\"");
            // the alert points at the marked input, and what is wrong stands at the input of the form that was sent alone
            assertThat(refused).contains("Check the marked fields below.").containsOnlyOnce("class=\"field-error\"")
                    .contains("id=\"" + decision.toLowerCase(Locale.ROOT) + "-reason-error-" + proposal
                            + "\" class=\"field-error\">Use 10 to 1000 characters.");
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10282")
    @Test
    @DisplayName("The settings of a shared set are folded, and a refused form of theirs (a name of spaces, a reason that is too short) "
            + "comes back in the open settings; a refused rule leaves them folded")
    void aRefusedSettingComesBackOpen() throws Exception {
        RuleSet set = ruleSet(Kind.SHARED);
        Browser owner = Browser.signedIn(mvc);
        String folded = "<details class=\"disclosure\">";
        String open = "<details class=\"disclosure\" open=\"open\">";
        String name = "id=\"rename-set-name\"";
        assertThat(around(page(owner, set.page()), name)).contains(folded);

        String renamed = refusedForm(owner, set, "/rename", Form.of("name", "  ", "shown",
                owner.shown(set.page(), set.page() + "/rename")));
        assertThat(around(renamed, name)).contains(open);
        assertThat(renamed).contains("id=\"rename-set-name-error\" class=\"field-error\">Enter a value.");
        assertThat(around(refusedForm(owner, set, "/all-projects",
                Form.of("allProjects", "true", "version", "0", "reason", "Short")), name))
                .contains(open);
        assertThat(around(refusedForm(owner, set, "/drafts", with(with(changeForm(set), "level", "NONE"),
                "expectedDraftRev", Long.toString(seeds.shownDraftRev(set.code())))), name)).contains(folded);
    }

    private static String refusedForm(Browser owner, RuleSet set, String form, MultiValueMap<String, String> fields) throws Exception {
        return owner.perform(owner.form(set.page() + form, fields, owner.csrfOf(set.page())))
                .andExpect(status().is4xxClientError()).andReturn().getResponse().getContentAsString();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10123")
    @ParameterizedTest
    @EnumSource(Kind.class)
    @DisplayName("A discard from a page that shows an earlier text of the draft is refused with 409, comes back with the state it sent and is refused again; without that state it is refused with 400, and the page loaded anew discards the draft")
    void aDiscardFromAnOldPageIsRefused(Kind kind) throws Exception {
        RuleSet set = ruleSet(kind);
        seeds.stageDraft(set.code(), draft(set.ruleId(), WorkRuleDraftAction.CHANGE, "Shown on the page"));
        Browser owner = Browser.signedIn(mvc);
        String shown = shownRevs(page(owner, set.page())).getFirst();
        seeds.stageDraft(set.code(), draft(set.ruleId(), WorkRuleDraftAction.CHANGE, "Staged since"));
        String address = set.page() + "/drafts/delete";
        MultiValueMap<String, String> form = Form.of("ruleId", set.ruleId());

        assertRefusedTwice(owner, set, address, form, "rules", shown);

        String now = shownRevs(page(owner, set.page())).getFirst();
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
            String shown = shownRevs(page(owner, page)).getFirst();
            seeds.stageDraft(set.code(), draft(set.ruleId(), WorkRuleDraftAction.CHANGE, "Staged since"));
            String address = set.page() + (revert ? "/revert" : "/publish");
            MultiValueMap<String, String> form = revert ? Form.of("revNo", "1") : Form.of("reason", REASON);

            assertRefusedTwice(owner, set, address, form, tab, shown);
            assertThat(read.findSet(set.code()).latestRevNo()).as("the published revision").isEqualTo(1L);

            String now = shownRevs(page(owner, page)).getFirst();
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
        String shown = shownRevs(page(owner, proposals)).getFirst();
        publish.publishAsOwner(set.code(), REASON, null, TestOwners.OWNER);
        String csrf = owner.csrfOf(proposals);

        String refused = owner.perform(owner.form(decide, with(ACCEPT, "expectedDraftRev", shown), csrf))
                .andExpect(status().isConflict()).andReturn().getResponse().getContentAsString();

        assertThat(shownRevs(refused)).as("what the forms that came back send").containsExactly(shown);
        assertThat(refused).contains("The content changed after you opened this page, so nothing was saved.")
                .containsPattern("<a [^>]*href=\"" + Pattern.quote(proposals)
                        + "\" data-spa-bypass=\"true\">Load latest</a>");
        owner.perform(owner.form(decide, ACCEPT, csrf)).andExpect(status().isBadRequest());
        assertThat(draftTitles(set)).isEmpty();
        assertThat(read.proposalsOfSet(set.code(), null)).extracting(ProposalView::state)
                .containsExactly(WorkRuleProposalState.PENDING);

        String now = shownRevs(page(owner, proposals)).getFirst();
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

        String refused = owner.perform(owner.form(set.page() + "/proposals/" + proposal + "/decide",
                with(ACCEPT, "expectedDraftRev", Long.toString(seeds.shownDraftRev(set.code()))), owner.csrfOf(set.page()))).andExpect(status().isConflict()).andReturn().getResponse().getContentAsString();

        assertThat(refused).contains("Rule " + set.ruleId() + " already has a staged draft",
                        "Publish or discard that draft, then accept the proposal again.")
                .contains("<a href=\"" + set.page() + "?tab=rules\">Show the staged drafts</a>");
        assertThat(draftTitles(set)).containsExactly("Staged since");
        assertThat(read.proposalsOfSet(set.code(), null)).extracting(ProposalView::state)
                .containsExactly(WorkRuleProposalState.PENDING);
    }
}
