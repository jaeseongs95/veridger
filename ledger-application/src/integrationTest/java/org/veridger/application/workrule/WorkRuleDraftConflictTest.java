// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.workrule;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.veridger.testing.Refusals.failedWith;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.admin.GrantService;
import org.veridger.application.admin.GrantService.GrantCommand;
import org.veridger.application.support.Expect;
import org.veridger.application.support.HeldTransaction;
import org.veridger.application.support.HeldTransaction.Met;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.Scenario;
import org.veridger.application.workrule.WorkRuleModels.DraftInput;
import org.veridger.application.workrule.WorkRuleModels.DraftItemView;
import org.veridger.application.workrule.WorkRuleModels.ProposalView;
import org.veridger.application.write.RuleDecideCommand;
import org.veridger.application.write.RuleProposeCommand;
import org.veridger.application.write.RulesPublishCommand;
import org.veridger.application.write.WorkRuleWriteService;
import org.veridger.application.write.WriteResult.RulesPublishResult;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.ErrorCode;
import org.veridger.domain.workrule.WorkRuleDraftAction;
import org.veridger.domain.workrule.WorkRuleProposalState;
import org.veridger.testing.TestOwners;

/**
 * A draft that somebody staged is not lost to a request that did not see it: the owner's save and discard name the drafts that
 * their page showed, and an accepted proposal takes no place that a draft has.
 */
@VeridgerKind("INT")
@LedgerServiceTest
class WorkRuleDraftConflictTest {

    private static final String PROPOSER = "claude:conflict-proposer";
    private static final String PUBLISHER = "codex:conflict-publisher";

    /** What a refused request must leave as it was: the drafts, the proposals and the rows that tell who changed what. */
    private record Stored(List<DraftItemView> drafts, long draftRev, List<ProposalView> proposals, long setAudits,
            long proposalAudits, long history) {

        static Stored of(Scenario s) {
            WorkRuleReadService read = s.bean(WorkRuleReadService.class);
            List<ProposalView> proposals = read.proposalsOfSet(s.code(), null);
            return new Stored(read.draftsOfSet(s.code()), s.shownDraftRev(s.code()), proposals,
                    s.ownerAuditCountForSubject(s.code()),
                    proposals.stream().mapToLong(each -> s.ownerAuditCountForSubject(each.proposalId())).sum(),
                    s.historyCount());
        }
    }

    private static DraftInput draft(@Nullable String ruleId, WorkRuleDraftAction action, String title) {
        return new DraftInput(ruleId, action, "MUST", List.of("GENERAL"), "ALL", "PROCESS", null, null, null, 10, title,
                "The body of the rule.");
    }

    /** A rule of the project that is published, so that it can be changed and retired. */
    private static String publishedRule(Scenario s) {
        String ruleId = s.stageDraft(s.code(), draft(null, WorkRuleDraftAction.ADD, "Published")).ruleId();
        s.bean(WorkRulePublishService.class).publishAsOwner(s.code(), Scenario.REASON, null, TestOwners.OWNER);
        return ruleId;
    }

    private static void save(Scenario s, DraftInput input, long shownDraftRev) {
        s.bean(WorkRuleDraftService.class).saveDraftAsOwner(s.code(), input, shownDraftRev, TestOwners.OWNER);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10112")
    @ParameterizedTest
    @EnumSource(value = WorkRuleDraftAction.class, names = {"CHANGE", "RETIRE"})
    @DisplayName("A draft of a published rule that was staged after the page was opened is not replaced by an edit or a retirement from that page: VERSION_CONFLICT, the draft stays and nothing is audited; from the page as it is now the save goes through")
    void aSaveDoesNotReplaceADraftThatItsPageDidNotShow(WorkRuleDraftAction action, Scenario s) {
        String ruleId = publishedRule(s);
        long shown = s.shownDraftRev(s.code());
        s.stageDraft(s.code(), draft(ruleId, WorkRuleDraftAction.CHANGE, "Staged since"));
        Stored before = Stored.of(s);
        DraftInput mine = draft(ruleId, action, "From the old page");

        Expect.fails(() -> save(s, mine, shown), ConflictCode.VERSION_CONFLICT);

        assertThat(Stored.of(s)).isEqualTo(before);
        assertThat(before.drafts()).extracting(DraftItemView::title).containsExactly("Staged since");
        save(s, mine, before.draftRev());
        assertThat(Stored.of(s).drafts()).singleElement().satisfies(saved -> {
            assertThat(saved.action()).isEqualTo(action);
            assertThat(saved.title()).isEqualTo(action == WorkRuleDraftAction.RETIRE ? "Published" : "From the old page");
        });
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10113")
    @Test
    @DisplayName("An edit of the draft of a new rule from a page that shows its earlier text is refused with VERSION_CONFLICT: the later text stays and nothing is audited")
    void aSaveDoesNotReplaceALaterTextOfANewRule(Scenario s) {
        String ruleId = s.stageDraft(s.code(), draft(null, WorkRuleDraftAction.ADD, "First text")).ruleId();
        long shown = s.shownDraftRev(s.code());
        s.stageDraft(s.code(), draft(ruleId, WorkRuleDraftAction.ADD, "Later text"));
        Stored before = Stored.of(s);

        Expect.fails(() -> save(s, draft(ruleId, WorkRuleDraftAction.ADD, "From the old page"), shown),
                ConflictCode.VERSION_CONFLICT);

        assertThat(Stored.of(s)).isEqualTo(before);
        assertThat(before.drafts()).extracting(DraftItemView::title).containsExactly("Later text");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10114")
    @Test
    @DisplayName("A draft that was edited after the page was opened is not discarded from that page: VERSION_CONFLICT, the edited draft stays and nothing is audited; from the page as it is now it is discarded")
    void aDiscardDoesNotDeleteADraftEditedSince(Scenario s) {
        WorkRuleDraftService drafts = s.bean(WorkRuleDraftService.class);
        String ruleId = s.stageDraft(s.code(), draft(null, WorkRuleDraftAction.ADD, "First text")).ruleId();
        long shown = s.shownDraftRev(s.code());
        s.stageDraft(s.code(), draft(ruleId, WorkRuleDraftAction.ADD, "Later text"));
        Stored before = Stored.of(s);

        Expect.fails(() -> drafts.deleteDraftAsOwner(s.code(), ruleId, shown, TestOwners.OWNER), ConflictCode.VERSION_CONFLICT);

        assertThat(Stored.of(s)).isEqualTo(before);
        assertThat(before.drafts()).extracting(DraftItemView::title).containsExactly("Later text");
        drafts.deleteDraftAsOwner(s.code(), ruleId, before.draftRev(), TestOwners.OWNER);
        assertThat(Stored.of(s).drafts()).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10115")
    @Test
    @DisplayName("Of two saves of one rule from the same page at the same time, the one that comes second waits for the first and is refused with VERSION_CONFLICT, so the text of the first stays")
    void ofTwoSavesFromOnePageTheSecondIsRefused(Scenario s) throws Exception {
        String ruleId = publishedRule(s);
        long shown = s.shownDraftRev(s.code());
        // the holder locks the row and leaves it unwritten: only the first save changes what the second one finds
        HeldTransaction<String> holder = HeldTransaction.start(s.ctx(), () -> s.ctx().jdbc()
                .sql("SELECT set_code FROM work_rule_set WHERE set_code = :code FOR UPDATE").param("code", s.code())
                .query(String.class).single());

        Met<Optional<ErrorCode>, Optional<ErrorCode>> met = holder.commitBeforeBoth(
                () -> Expect.outcome(() -> save(s, draft(ruleId, WorkRuleDraftAction.CHANGE, "First"), shown)),
                () -> Expect.outcome(() -> save(s, draft(ruleId, WorkRuleDraftAction.CHANGE, "Second"), shown)));

        assertThat(met).isEqualTo(new Met<>(Optional.empty(), Optional.of(ConflictCode.VERSION_CONFLICT)));
        assertThat(Stored.of(s).drafts()).extracting(DraftItemView::title).containsExactly("First");
    }

    /** The three ways to publish the drafts of a project. */
    enum Publisher {
        CONSOLE {
            @Override
            void publish(Scenario s, long shownDraftRev) {
                s.bean(WorkRulePublishService.class).publishAsOwner(s.code(), Scenario.REASON, shownDraftRev, TestOwners.OWNER);
            }
        },
        COMMAND_LINE {
            @Override
            void publish(Scenario s, long shownDraftRev) {
                s.bean(WorkRulePublishService.class).publishAsOwner(s.code(), Scenario.REASON, null, TestOwners.OWNER);
            }
        },
        SESSION {
            @Override
            void publish(Scenario s, long shownDraftRev) {
                s.bean(GrantService.class).grant(new GrantCommand(PUBLISHER, s.projectId(), List.of("rule_publish"), null, null),
                        TestOwners.OWNER);
                s.bean(WorkRuleWriteService.class).publish(PUBLISHER, publication(s, shownDraftRev));
            }
        };

        abstract void publish(Scenario s, long shownDraftRev);
    }

    private static RulesPublishCommand publication(Scenario s, long shownDraftRev) {
        return new RulesPublishCommand(Scenario.uuid(), s.projectId(), shownDraftRev, Scenario.REASON);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10119")
    @ParameterizedTest
    @EnumSource(Publisher.class)
    @DisplayName("Whoever publishes the drafts, a page that was opened before the publication is out of date: its save and its publication are refused with VERSION_CONFLICT and nothing changes")
    void aPageFromBeforeAPublicationIsOutOfDate(Publisher publisher, Scenario s) {
        String ruleId = publishedRule(s);
        s.stageDraft(s.code(), draft(ruleId, WorkRuleDraftAction.CHANGE, "Published since"));
        long shown = s.shownDraftRev(s.code());
        publisher.publish(s, shown);
        Stored before = Stored.of(s);

        Expect.fails(() -> save(s, draft(ruleId, WorkRuleDraftAction.CHANGE, "From the old page"), shown),
                ConflictCode.VERSION_CONFLICT);
        Expect.fails(() -> Publisher.CONSOLE.publish(s, shown), ConflictCode.VERSION_CONFLICT);

        assertThat(Stored.of(s)).isEqualTo(before);
        assertThat(before.drafts()).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10120")
    @Test
    @DisplayName("A publication of a session that is sent again with its operation key gets the first answer and changes nothing; with a new key it is refused with VERSION_CONFLICT")
    void aPublicationSentAgainGetsItsFirstAnswer(Scenario s) {
        WorkRuleWriteService writes = s.bean(WorkRuleWriteService.class);
        s.bean(GrantService.class).grant(new GrantCommand(PUBLISHER, s.projectId(), List.of("rule_publish"), null, null),
                TestOwners.OWNER);
        s.stageDraft(s.code(), draft(null, WorkRuleDraftAction.ADD, "New rule"));
        RulesPublishCommand command = publication(s, s.shownDraftRev(s.code()));
        RulesPublishResult first = writes.publish(PUBLISHER, command);
        Stored before = Stored.of(s);

        RulesPublishResult again = writes.publish(PUBLISHER, command);

        assertThat(again).usingRecursiveComparison().ignoringFields("status").isEqualTo(first);
        long shown = Objects.requireNonNull(command.expectedDraftRev());
        Expect.fails(() -> writes.publish(PUBLISHER, publication(s, shown)), ConflictCode.VERSION_CONFLICT);
        assertThat(Stored.of(s)).isEqualTo(before);
    }

    /** Two proposals for one published rule; the first has been accepted, so its draft is staged. */
    private record Rivals(String ruleId, String waiting) {

        static Rivals of(Scenario s, WorkRuleDraftAction action) {
            GrantService grants = s.bean(GrantService.class);
            grants.grant(new GrantCommand(PROPOSER, s.projectId(), List.of("rule_propose"), null, null), TestOwners.OWNER);
            grants.grant(new GrantCommand(PUBLISHER, s.projectId(), List.of("rule_publish"), null, null), TestOwners.OWNER);
            String ruleId = publishedRule(s);
            String accepted = propose(s, ruleId, WorkRuleDraftAction.CHANGE, "Accepted first");
            String waiting = propose(s, ruleId, action, "Accepted second");
            s.bean(WorkRuleDraftService.class).decideProposalAsOwner(s.code(), accepted, true, Scenario.REASON, 0L,
                    s.shownDraftRev(s.code()), TestOwners.OWNER);
            return new Rivals(ruleId, waiting);
        }

        private static String propose(Scenario s, String ruleId, WorkRuleDraftAction action, String title) {
            boolean change = action == WorkRuleDraftAction.CHANGE;
            return s.bean(WorkRuleWriteService.class).propose(PROPOSER, new RuleProposeCommand(Scenario.uuid(), s.projectId(),
                    s.code(), action.name(), ruleId, change ? title : null, change ? "The proposed body." : null,
                    change ? "MUST" : null, change ? List.of("GENERAL") : null, change ? "ALL" : null,
                    change ? "PROCESS" : null, null, null, null, Scenario.REASON)).proposalId();
        }

        void assertRefusedLeaving(Scenario s, Stored before) {
            assertThat(Stored.of(s)).isEqualTo(before);
            assertThat(before.drafts()).extracting(DraftItemView::title).containsExactly("Accepted first");
            assertThat(before.proposals()).filteredOn(each -> each.proposalId().equals(waiting)).singleElement()
                    .extracting(ProposalView::state).isEqualTo(WorkRuleProposalState.PENDING);
        }

        void assertStaged(Scenario s) {
            assertThat(Stored.of(s).drafts()).extracting(DraftItemView::originProposalId).containsExactly(waiting);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10116")
    @ParameterizedTest
    @EnumSource(value = WorkRuleDraftAction.class, names = {"CHANGE", "RETIRE"})
    @DisplayName("The owner who accepts a proposal for a rule that has a draft is refused with DRAFT_EXISTS: the draft stays, the proposal stays pending and nothing is recorded; once the draft is discarded the proposal is accepted")
    void anAcceptedProposalOfTheOwnerDoesNotReplaceADraft(WorkRuleDraftAction action, Scenario s) {
        WorkRuleDraftService drafts = s.bean(WorkRuleDraftService.class);
        Rivals rivals = Rivals.of(s, action);
        Stored before = Stored.of(s);

        assertThatThrownBy(() -> drafts.decideProposalAsOwner(s.code(), rivals.waiting(), true, Scenario.REASON, 0L,
                s.shownDraftRev(s.code()), TestOwners.OWNER))
                .satisfies(failedWith(ConflictCode.DRAFT_EXISTS, rivals.ruleId()));

        rivals.assertRefusedLeaving(s, before);
        s.discardDraft(s.code(), rivals.ruleId());
        drafts.decideProposalAsOwner(s.code(), rivals.waiting(), true, Scenario.REASON, 0L, s.shownDraftRev(s.code()), TestOwners.OWNER);
        rivals.assertStaged(s);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10121")
    @Test
    @DisplayName("The owner who accepts a proposal from a page that was opened before the drafts were published is refused with VERSION_CONFLICT and nothing changes; from the page as it is now the proposal is accepted, although it was made for the earlier version of the rule")
    void anAcceptFromBeforeAPublicationIsRefused(Scenario s) {
        WorkRuleDraftService drafts = s.bean(WorkRuleDraftService.class);
        Rivals rivals = Rivals.of(s, WorkRuleDraftAction.CHANGE);
        long shown = s.shownDraftRev(s.code());
        s.bean(WorkRulePublishService.class).publishAsOwner(s.code(), Scenario.REASON, shown, TestOwners.OWNER);
        Stored before = Stored.of(s);

        Expect.fails(() -> drafts.decideProposalAsOwner(s.code(), rivals.waiting(), true, Scenario.REASON, 0L, shown, TestOwners.OWNER),
                ConflictCode.VERSION_CONFLICT);

        assertThat(Stored.of(s)).isEqualTo(before);
        assertThat(before.drafts()).isEmpty();
        assertThat(before.proposals()).filteredOn(ProposalView::stale).extracting(ProposalView::proposalId)
                .contains(rivals.waiting());
        drafts.decideProposalAsOwner(s.code(), rivals.waiting(), true, Scenario.REASON, 0L, before.draftRev(), TestOwners.OWNER);
        rivals.assertStaged(s);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10117")
    @Test
    @DisplayName("The owner who accepts a proposal for a rule with a draft that the owner wrote is refused with DRAFT_EXISTS and keeps that draft")
    void anAcceptedProposalDoesNotReplaceTheDraftThatTheOwnerWrote(Scenario s) {
        Rivals rivals = Rivals.of(s, WorkRuleDraftAction.CHANGE);
        s.stageDraft(s.code(), draft(rivals.ruleId(), WorkRuleDraftAction.CHANGE, "Written by the owner"));
        Stored before = Stored.of(s);

        assertThatThrownBy(() -> s.bean(WorkRuleDraftService.class).decideProposalAsOwner(s.code(), rivals.waiting(), true,
                Scenario.REASON, 0L,
                s.shownDraftRev(s.code()), TestOwners.OWNER)).satisfies(failedWith(ConflictCode.DRAFT_EXISTS, rivals.ruleId()));

        assertThat(Stored.of(s)).isEqualTo(before);
        assertThat(before.drafts()).extracting(DraftItemView::title).containsExactly("Written by the owner");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10118")
    @ParameterizedTest
    @EnumSource(value = WorkRuleDraftAction.class, names = {"CHANGE", "RETIRE"})
    @DisplayName("A session that accepts a proposal for a rule that has the draft of another proposal is refused with DRAFT_EXISTS: the draft stays, the proposal stays pending, nothing is recorded, and the same operation key accepts it once the draft is discarded")
    void anAcceptedProposalOfASessionDoesNotReplaceADraft(WorkRuleDraftAction action, Scenario s) {
        WorkRuleWriteService writes = s.bean(WorkRuleWriteService.class);
        Rivals rivals = Rivals.of(s, action);
        Stored before = Stored.of(s);
        RuleDecideCommand accept = new RuleDecideCommand(Scenario.uuid(), s.projectId(), rivals.waiting(), "ACCEPT",
                Scenario.REASON, 0L);

        assertThatThrownBy(() -> writes.decide(PUBLISHER, accept))
                .satisfies(failedWith(ConflictCode.DRAFT_EXISTS, rivals.ruleId()));

        rivals.assertRefusedLeaving(s, before);
        assertThat(s.requestReceiptCountForKey(accept.operationKey())).isZero();
        s.discardDraft(s.code(), rivals.ruleId());
        writes.decide(PUBLISHER, accept);
        rivals.assertStaged(s);
    }
}
