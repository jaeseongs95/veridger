// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.workrule;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.veridger.testing.Refusals.refusal;

import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.admin.GrantService;
import org.veridger.application.admin.GrantService.GrantCommand;
import org.veridger.application.support.Expect;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.Scenario;
import org.veridger.application.workrule.WorkRuleModels.DraftInput;
import org.veridger.application.workrule.WorkRuleModels.DraftItemView;
import org.veridger.application.workrule.WorkRuleModels.ProposalView;
import org.veridger.application.workrule.WorkRuleModels.RuleDraftsView;
import org.veridger.application.workrule.WorkRuleModels.RuleItemView;
import org.veridger.application.workrule.WorkRuleModels.SetRevView;
import org.veridger.application.write.RuleProposeCommand;
import org.veridger.application.write.WorkRuleWriteService;
import org.veridger.domain.error.AdminCode;
import org.veridger.domain.error.AdminException;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.TransitionCode;
import org.veridger.domain.error.TrustCode;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.HistoryEntry;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.workrule.WorkRuleDraftAction;
import org.veridger.domain.workrule.WorkRuleProposalState;
import org.veridger.testing.TestOwners;

/** The owner puts a rule into effect in one step: one that they write, and one that a session proposed. */
@VeridgerKind("INT")
@LedgerServiceTest
class WorkRuleApplyTest {

    private static final String WHY = "a rule for the test of one step";

    private static DraftInput rule(@Nullable String ruleId, WorkRuleDraftAction action, String title) {
        return new DraftInput(ruleId, action, "MUST", List.of("GENERAL"), "ALL", "PROCESS", null, null, null, 10, title,
                "The body of " + title);
    }

    private static List<String> titles(Scenario s, String projectId) {
        return s.bean(WorkRuleReadService.class).readRules(projectId, null, null, true, null, "json", null).rules().stream()
                .map(RuleItemView::title).toList();
    }

    private static List<String> drafts(Scenario s, String setCode) {
        return s.bean(WorkRuleReadService.class).draftsOfSet(setCode).stream().map(DraftItemView::title).toList();
    }

    /** Applies a rule of a set that no more than its own project follows. */
    private static String apply(Scenario s, String setCode, DraftInput input, @Nullable String reason) {
        return s.bean(WorkRuleApplyService.class).applyRule(setCode, input, s.shownDraftRev(setCode), reason, TestOwners.OWNER, () -> {
            throw new AssertionError("a set of one project needs no new sign-in");
        }).ruleId();
    }

    private static String propose(Scenario s, String session, String setCode, WorkRuleDraftAction action, @Nullable String ruleId,
            @Nullable String title) {
        s.bean(GrantService.class).grant(new GrantCommand(session, s.projectId(), List.of("rule_propose"), null, null),
                TestOwners.OWNER);
        boolean add = action == WorkRuleDraftAction.ADD;
        return s.bean(WorkRuleWriteService.class).propose(session, new RuleProposeCommand(Scenario.uuid(), s.projectId(), setCode,
                action.token(), ruleId, title, add ? "The proposed body" : null, add ? "SHOULD" : null,
                add ? List.of("GENERAL") : null, add ? "ALL" : null, add ? "PROCESS" : null, null, null, null, WHY)).proposalId();
    }

    private static ProposalView proposal(Scenario s, String id) {
        return s.bean(WorkRuleReadService.class).proposalsOfProject(s.projectId(), null).stream()
                .filter(p -> id.equals(p.proposalId())).findFirst().orElseThrow();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10359")
    @Test
    @DisplayName("a rule that the owner writes, changes or retires takes effect at once and leaves the drafts that wait; gathered in the drafts it changes nothing until they are published")
    void aRuleOfTheOwnerTakesEffectAtOnce(Scenario s) {
        s.stageDraft(s.code(), rule(null, WorkRuleDraftAction.ADD, "Waiting"));
        assertThat(titles(s, s.projectId())).isEmpty();

        String written = apply(s, s.code(), rule(null, WorkRuleDraftAction.ADD, "Written"), null);
        assertThat(titles(s, s.projectId())).containsExactly("Written");
        apply(s, s.code(), rule(written, WorkRuleDraftAction.CHANGE, "Changed"), "the first text was not clear");
        assertThat(titles(s, s.projectId())).containsExactly("Changed");
        // saving what is in effect already changes nothing, and leaves no draft behind
        Expect.fails(() -> apply(s, s.code(), rule(written, WorkRuleDraftAction.CHANGE, "Changed"), null), TransitionCode.NO_CHANGE);
        apply(s, s.code(), rule(written, WorkRuleDraftAction.RETIRE, "Changed"), null);
        assertThat(titles(s, s.projectId())).isEmpty();

        assertThat(drafts(s, s.code())).containsExactly("Waiting");
        assertThat(s.bean(WorkRuleReadService.class).revisionsOfSet(s.code())).extracting(SetRevView::reason)
                .containsExactly("The owner retired this rule", "the first text was not clear", "The owner wrote this rule");
        s.bean(WorkRulePublishService.class).publishAsOwner(s.code(), WHY, s.shownDraftRev(s.code()), TestOwners.OWNER);
        assertThat(titles(s, s.projectId())).containsExactly("Waiting");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10460")
    @Test
    @DisplayName("a change or the retirement of a rule that takes effect at once leaves the draft that waits for the same rule")
    void aDraftOfTheSameRuleWaitsOn(Scenario s) {
        String written = apply(s, s.code(), rule(null, WorkRuleDraftAction.ADD, "Written"), null);
        s.stageDraft(s.code(), rule(written, WorkRuleDraftAction.CHANGE, "Gathered"));

        apply(s, s.code(), rule(written, WorkRuleDraftAction.CHANGE, "At once"), null);
        assertThat(titles(s, s.projectId())).containsExactly("At once");
        assertThat(drafts(s, s.code())).containsExactly("Gathered");

        apply(s, s.code(), rule(written, WorkRuleDraftAction.RETIRE, "At once"), null);
        assertThat(titles(s, s.projectId())).isEmpty();
        assertThat(drafts(s, s.code())).containsExactly("Gathered");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10360")
    @Test
    @DisplayName("an approved proposal takes effect in one step, with the reason of the proposal unless the owner gives another, and the history keeps the decision and the rule; when the rule has a draft or nothing changes, nothing is written")
    void anApprovedProposalTakesEffect(Scenario s) {
        WorkRuleApplyService applying = s.bean(WorkRuleApplyService.class);
        String session = "claude:one-step-proposer";
        s.stageDraft(s.code(), rule(null, WorkRuleDraftAction.ADD, "Waiting"));
        String added = propose(s, session, s.code(), WorkRuleDraftAction.ADD, null, "Proposed");

        String ruleId = applying.applyProposal(s.code(), added, " ", 0L, s.shownDraftRev(s.code()), TestOwners.OWNER, () -> { })
                .ruleId();
        assertThat(titles(s, s.projectId())).containsExactly("Proposed");
        assertThat(proposal(s, added)).extracting(ProposalView::state, ProposalView::decidedBy, ProposalView::decisionReason)
                .containsExactly(WorkRuleProposalState.ACCEPTED, TestOwners.OWNER.value(), WHY);
        assertThat(s.history(HistoryEntity.RULE_PROPOSAL, added)).last()
                .extracting(HistoryEntry::toState, HistoryEntry::reason).containsExactly("ACCEPTED", WHY);
        assertThat(s.history(HistoryEntity.RULE, ruleId)).extracting(HistoryEntry::reason).containsExactly(WHY);

        String better = propose(s, session, s.code(), WorkRuleDraftAction.CHANGE, ruleId, "Better");
        applying.applyProposal(s.code(), better, "the owner likes this text", 0L, s.shownDraftRev(s.code()), TestOwners.OWNER,
                () -> { });
        assertThat(titles(s, s.projectId())).containsExactly("Better");
        assertThat(s.bean(WorkRuleReadService.class).revisionsOfSet(s.code()).getFirst().reason())
                .isEqualTo("the owner likes this text");

        // the same text again would change nothing, and the draft of a rule is not replaced: the proposal waits on
        String same = propose(s, session, s.code(), WorkRuleDraftAction.CHANGE, ruleId, "Better");
        Expect.fails(() -> applying.applyProposal(s.code(), same, null, 0L, s.shownDraftRev(s.code()), TestOwners.OWNER, () -> { }),
                TransitionCode.NO_CHANGE);
        s.stageDraft(s.code(), rule(ruleId, WorkRuleDraftAction.CHANGE, "Of the owner"));
        Expect.fails(() -> applying.applyProposal(s.code(), same, null, 0L, s.shownDraftRev(s.code()), TestOwners.OWNER, () -> { }),
                ConflictCode.DRAFT_EXISTS);
        assertThat(proposal(s, same).state()).isEqualTo(WorkRuleProposalState.PENDING);
        assertThat(titles(s, s.projectId())).containsExactly("Better");
        assertThat(drafts(s, s.code())).containsExactlyInAnyOrder("Waiting", "Of the owner");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10361")
    @Test
    @DisplayName("the owner proves who they are once when a rule takes effect in every project, and not when it is gathered in the drafts or when a set without published rules is turned on or off for all projects; without the proof nothing is written")
    void onlyARuleForEveryProjectAsksForAProof(Scenario s) {
        WorkRuleApplyService applying = s.bean(WorkRuleApplyService.class);
        WorkRuleSetService sets = s.bean(WorkRuleSetService.class);
        String code = "ONE" + s.code();
        sets.addSharedSet(code, "Rules of every project", TestOwners.OWNER);
        List<String> proofs = new ArrayList<>();
        Runnable proof = () -> proofs.add("spent");
        Runnable none = () -> {
            throw new AdminException(AdminCode.REAUTH_REQUIRED, List.of());
        };
        for (boolean on : List.of(true, false, true)) {
            sets.setAllProjects(code, on, WHY, null, TestOwners.OWNER, proof);
        }
        try {
            DraftInput input = rule(null, WorkRuleDraftAction.ADD, "For all");
            s.stageDraft(code, rule(null, WorkRuleDraftAction.ADD, "Gathered"));
            assertThat(proofs).isEmpty();

            assertThatThrownBy(() -> applying.applyRule(code, input, s.shownDraftRev(code), null, TestOwners.OWNER, none))
                    .isInstanceOf(AdminException.class);
            assertThat(titles(s, s.projectId())).isEmpty();
            assertThat(drafts(s, code)).containsExactly("Gathered");

            applying.applyRule(code, input, s.shownDraftRev(code), null, TestOwners.OWNER, proof);
            assertThat(proofs).hasSize(1);
            assertThat(titles(s, s.projectId())).containsExactly("For all");
            String proposed = propose(s, "claude:all-proposer", code, WorkRuleDraftAction.ADD, null, "Proposed for all");
            applying.applyProposal(code, proposed, null, 0L, s.shownDraftRev(code), TestOwners.OWNER, proof);
            assertThat(proofs).hasSize(2);
            assertThatThrownBy(() -> sets.setAllProjects(code, false, WHY, null, TestOwners.OWNER, none))
                    .isInstanceOf(AdminException.class);
        } finally {
            sets.setAllProjects(code, false, WHY, TestOwners.OWNER);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10362")
    @Test
    @DisplayName("a session that proposed a rule reads the state of its proposals with ledger_rule_drafts: pending, accepted, or rejected with the reason; it sees neither the drafts nor the proposals of others")
    void aProposerReadsTheDecision(Scenario s) {
        RuleDraftsService reading = s.bean(RuleDraftsService.class);
        String session = "claude:asks-what-became-of-it";
        String other = "claude:another-proposer";
        s.stageDraft(s.code(), rule(null, WorkRuleDraftAction.ADD, "Secret of the owner"));
        String accepted = propose(s, session, s.code(), WorkRuleDraftAction.ADD, null, "Good");
        String rejected = propose(s, session, s.code(), WorkRuleDraftAction.ADD, null, "Bad");
        String pending = propose(s, session, s.code(), WorkRuleDraftAction.ADD, null, "Open");
        String foreign = propose(s, other, s.code(), WorkRuleDraftAction.ADD, null, "Of another");
        s.bean(WorkRuleApplyService.class).applyProposal(s.code(), accepted, null, 0L, s.shownDraftRev(s.code()), TestOwners.OWNER,
                () -> { });
        s.bean(WorkRuleDraftService.class).decideProposalAsOwner(s.code(), rejected, false, "there is such a rule already", 0L, 0L,
                TestOwners.OWNER);

        RuleDraftsView view = reading.drafts(session, s.projectId());
        assertThat(view.ownProposals()).extracting(ProposalView::proposalId, ProposalView::state, ProposalView::decisionReason)
                .containsExactlyInAnyOrder(tuple(accepted, WorkRuleProposalState.ACCEPTED, WHY),
                        tuple(rejected, WorkRuleProposalState.REJECTED, "there is such a rule already"),
                        tuple(pending, WorkRuleProposalState.PENDING, null));
        assertThat(view.items()).isEmpty();
        assertThat(view.pendingProposals()).isEmpty();
        assertThat(view.diff()).isNull();

        // who may publish sees what waits, of all sessions, and their own proposals beside it
        s.bean(GrantService.class).grant(new GrantCommand(other, s.projectId(), List.of("rule_publish"), null, null),
                TestOwners.OWNER);
        RuleDraftsView publisher = reading.drafts(other, s.projectId());
        assertThat(publisher.pendingProposals()).extracting(ProposalView::proposalId).containsExactlyInAnyOrder(pending, foreign);
        assertThat(publisher.ownProposals()).extracting(ProposalView::proposalId).containsExactly(foreign);
        assertThat(publisher.items()).extracting(DraftItemView::title).containsExactly("Secret of the owner");
        Expect.fails(() -> reading.drafts("claude:neither", s.projectId()), TrustCode.SESSION_NOT_GRANTED);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10363")
    @Test
    @DisplayName("a proposal for a set that is not linked or that is retired is refused with that reason, what the owner can do, and the sets that apply")
    void aRefusedProposalTellsWhereARuleCanGo(Scenario s) {
        WorkRuleSetService sets = s.bean(WorkRuleSetService.class);
        String linked = "LNK" + s.code();
        String apart = "APT" + s.code();
        sets.addSharedSet(linked, "Linked", TestOwners.OWNER);
        sets.linkSharedSet(s.projectId(), linked, null, TestOwners.OWNER);
        sets.addSharedSet(apart, "Not linked", TestOwners.OWNER);
        String applying = s.code() + ", " + linked + ", COMMON";

        assertThatThrownBy(() -> propose(s, "claude:lost", apart, WorkRuleDraftAction.ADD, null, "Lost"))
                .satisfies(refusal("set_code", ValidationReason.WORK_RULE_SET_NOT_LINKED, apart, applying));
        sets.retireSharedSet(apart, TestOwners.OWNER);
        assertThatThrownBy(() -> propose(s, "claude:lost", apart, WorkRuleDraftAction.ADD, null, "Lost"))
                .satisfies(refusal("set_code", ValidationReason.WORK_RULE_SET_RETIRED, apart, applying));
        String forEverybody = propose(s, "claude:lost", "COMMON", WorkRuleDraftAction.ADD, null, "For everybody");
        // every test shares that set: nothing of this one stays waiting there
        s.bean(WorkRuleDraftService.class).decideProposalAsOwner("COMMON", forEverybody, false, WHY, 0L, 0L, TestOwners.OWNER);
        assertThat(forEverybody).startsWith("COMMON-P-");
    }
}
