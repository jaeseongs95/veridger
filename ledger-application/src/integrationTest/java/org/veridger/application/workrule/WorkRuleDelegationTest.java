// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.workrule;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.veridger.testing.Refusals.refusal;

import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.admin.GrantService;
import org.veridger.application.admin.GrantService.GrantCommand;
import org.veridger.application.admin.GrantService.SyncCommand;
import org.veridger.application.admin.ProjectAttributeService;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.Scenario;
import org.veridger.application.workrule.WorkRuleModels.DraftInput;
import org.veridger.application.workrule.WorkRuleModels.RuleDraftsView;
import org.veridger.application.write.RuleDecideCommand;
import org.veridger.application.write.RuleProposeCommand;
import org.veridger.application.write.RulesAckCommand;
import org.veridger.application.write.RulesPublishCommand;
import org.veridger.application.write.WorkRuleWriteService;
import org.veridger.application.write.WriteResult.RuleDecideResult;
import org.veridger.application.write.WriteResult.RuleProposeResult;
import org.veridger.application.write.WriteResult.RulesPublishResult;
import org.veridger.database.repository.WorkRuleReadRepository;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.ConflictException;
import org.veridger.domain.error.TransitionCode;
import org.veridger.domain.error.TransitionException;
import org.veridger.domain.error.TrustCode;
import org.veridger.domain.error.TrustException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.ProjectAttrDef;
import org.veridger.domain.model.ProjectAttrInput;
import org.veridger.domain.workrule.WorkRuleDraftAction;
import org.veridger.testing.TestOwners;

/**
 * End-to-end PostgreSQL tests for delegated project-set publishing ({@code rule_publish}), proposal lifecycle
 * ({@code rule_propose}), signed draft reads ({@code ledger_rule_drafts}), self-approval prevention, external override
 * protection, owner draft protection, stale proposal rejection, lockless pre-check sentinel stability, and revocation.
 */
@VeridgerKind("INT")
@LedgerServiceTest
class WorkRuleDelegationTest {

    private static final String PROPOSER = "claude:rule-proposer";
    private static final String PUBLISHER = "codex:rule-publisher";

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8876")
    @Test
    @DisplayName("Full delegated publish workflow: propose -> rule_drafts -> rule_decide -> rules_publish, self-approval, pre-check sentinel, and revocation")
    void delegatedPublishWorkflowAndGuards(Scenario s) {
        GrantService grants = s.bean(GrantService.class);
        WorkRuleWriteService writes = s.bean(WorkRuleWriteService.class);
        RuleDraftsService draftsRead = s.bean(RuleDraftsService.class);
        WorkRuleReadService read = s.bean(WorkRuleReadService.class);
        WorkRuleSetService sets = s.bean(WorkRuleSetService.class);
        WorkRuleDraftService ownerDrafts = s.bean(WorkRuleDraftService.class);
        WorkRulePublishService ownerPublish = s.bean(WorkRulePublishService.class);
        WorkRuleReadRepository readRepo = s.bean(WorkRuleReadRepository.class);

        // Without RULE_PROPOSE / RULE_PUBLISH -> SESSION_NOT_GRANTED
        assertThatThrownBy(() -> writes.propose(PROPOSER, new RuleProposeCommand(Scenario.uuid(), s.projectId(),
                s.code(), "ADD", null, "Rule A", "Body A", "MUST", List.of("GENERAL"), "ALL", "PROCESS",
                null, null, Scenario.REASON)))
                .isInstanceOfSatisfying(TrustException.class,
                        e -> assertThat(e.code()).isEqualTo(TrustCode.SESSION_NOT_GRANTED));
        assertThatThrownBy(() -> draftsRead.drafts(PUBLISHER, s.projectId()))
                .isInstanceOfSatisfying(TrustException.class,
                        e -> assertThat(e.code()).isEqualTo(TrustCode.SESSION_NOT_GRANTED));

        // Grant RULE_PROPOSE to PROPOSER and RULE_PUBLISH to PUBLISHER (plus RULE_PROPOSE on PUBLISHER to test SAME_SESSION)
        grants.grant(new GrantCommand(PROPOSER, s.projectId(), List.of("rule_propose"), null, null), TestOwners.OWNER);
        grants.grant(new GrantCommand(PUBLISHER, s.projectId(), List.of("rule_publish", "rule_propose"), null, null),
                TestOwners.OWNER);

        // Propose ADD on rev-0 project succeeds; proposal does not change published rules
        RuleProposeResult p1 = writes.propose(PROPOSER, new RuleProposeCommand(Scenario.uuid(), s.projectId(),
                s.code(), "ADD", null, "First rule", "First body", "MUST", List.of("BEFORE_COMPLETE"),
                "ALL", "PROCESS", null, "Quote 1", Scenario.REASON));
        assertThat(p1.proposalId()).isEqualTo(s.code() + "-P-0001");
        assertThat(read.readRules(s.projectId(), null, null, true, null, "json", null).rules()).isEmpty();

        // Propose on non-applicable set -> VALIDATION_FAILED
        String unlinked = "UNL" + s.code();
        sets.addSharedSet(unlinked, "Unlinked", TestOwners.OWNER);
        assertThatThrownBy(() -> writes.propose(PROPOSER, new RuleProposeCommand(Scenario.uuid(), s.projectId(),
                unlinked, "ADD", null, "X", "Y", "SHOULD", List.of("GENERAL"), "ALL", "PROCESS",
                null, null, Scenario.REASON)))
                .satisfies(refusal("set_code", ValidationReason.WORK_RULE_SET_NOT_LINKED, unlinked, s.code() + ", COMMON"));

        // Link unlinked shared set (still unpublished!) -> proposal succeeds on shared set, but delegated decide fails SESSION_NOT_GRANTED
        sets.linkSharedSet(s.projectId(), unlinked, null, TestOwners.OWNER);
        RuleProposeResult sharedProp = writes.propose(PROPOSER, new RuleProposeCommand(Scenario.uuid(), s.projectId(),
                unlinked, "ADD", null, "Shared prop", "Shared body", "SHOULD", List.of("GENERAL"),
                "ALL", "PROCESS", null, null, Scenario.REASON));
        assertThatThrownBy(() -> writes.decide(PUBLISHER, new RuleDecideCommand(Scenario.uuid(), s.projectId(),
                sharedProp.proposalId(), "ACCEPT", Scenario.REASON, 0L)))
                .isInstanceOfSatisfying(TrustException.class,
                        e -> assertThat(e.code()).isEqualTo(TrustCode.SESSION_NOT_GRANTED));

        // Self-proposal by PUBLISHER -> delegated decide fails SAME_SESSION
        RuleProposeResult selfProp = writes.propose(PUBLISHER, new RuleProposeCommand(Scenario.uuid(), s.projectId(),
                s.code(), "ADD", null, "Self rule", "Self body", "SHOULD", List.of("GENERAL"),
                "ALL", "PROCESS", null, null, Scenario.REASON));
        assertThatThrownBy(() -> writes.decide(PUBLISHER, new RuleDecideCommand(Scenario.uuid(), s.projectId(),
                selfProp.proposalId(), "ACCEPT", Scenario.REASON, 0L)))
                .isInstanceOfSatisfying(TransitionException.class,
                        e -> assertThat(e.code()).isEqualTo(TransitionCode.SAME_SESSION));

        // Read drafts via RuleDraftsService -> untrusted_content=true, lists pending proposals
        RuleDraftsView snapDrafts = draftsRead.drafts(PUBLISHER, s.projectId());
        assertThat(snapDrafts.untrustedContent()).isTrue();
        assertThat(snapDrafts.pendingProposals()).extracting(WorkRuleModels.ProposalView::proposalId)
                .contains(p1.proposalId(), selfProp.proposalId());

        // PUBLISHER, who holds the delegation, accepts p1
        RuleDecideResult dec1 = writes.decide(PUBLISHER, new RuleDecideCommand(Scenario.uuid(), s.projectId(),
                p1.proposalId(), "ACCEPT", "Accepted by delegated reviewer", 0L));
        assertThat(dec1.draftRev()).isGreaterThan(snapDrafts.draftRev());

        // Lockless pre-check: wrong expected_draft_rev MUST NOT bump work_rule_lock.n!
        long sentinelBefore = readRepo.sentinelValue();
        assertThatThrownBy(() -> writes.publish(PUBLISHER, new RulesPublishCommand(Scenario.uuid(), s.projectId(),
                dec1.draftRev() + 50, "wrong draft rev")))
                .isInstanceOfSatisfying(ConflictException.class,
                        e -> assertThat(e.code()).isEqualTo(ConflictCode.VERSION_CONFLICT));
        long sentinelAfter = readRepo.sentinelValue();
        assertThat(sentinelAfter).isEqualTo(sentinelBefore);

        // Delegated publish succeeds with delegated=true; does NOT auto-ack PUBLISHER
        String pubKey = Scenario.uuid();
        RulesPublishCommand publishRev1 = new RulesPublishCommand(pubKey, s.projectId(), dec1.draftRev(),
                "Delegated publish of rev 1");
        RulesPublishResult pub1 = writes.publish(PUBLISHER, publishRev1);
        assertThat(pub1.setRevNo()).isEqualTo(1L);
        assertThat(pub1.rulesRev()).isEqualTo(1L);
        assertThat(s.bean(WorkRuleReadRepository.class).findSetRev(s.code(), 1L).orElseThrow().delegated()).isTrue();
        assertThat(s.bean(WorkRuleReadRepository.class).latestAckRev(s.projectId(), PUBLISHER)).isEmpty();

        // Replay returns cached result; different reason or expected_draft_rev -> OPERATION_CONFLICT
        RulesPublishResult replayed = writes.publish(PUBLISHER, publishRev1);
        assertThat(replayed.setSha256()).isEqualTo(pub1.setSha256());
        assertThatThrownBy(() -> writes.publish(PUBLISHER, new RulesPublishCommand(pubKey, s.projectId(),
                dec1.draftRev() + 1, "Delegated publish of rev 1")))
                .isInstanceOfSatisfying(ConflictException.class,
                        e -> assertThat(e.code()).isEqualTo(ConflictCode.OPERATION_CONFLICT));

        // Enable ACK: both PROPOSER (on propose) and PUBLISHER (on decide/publish) must ack current rev!
        s.bean(ProjectAttributeService.class).set(s.projectId(),
                List.of(ProjectAttrInput.single(ProjectAttrDef.RULES_ENFORCE, "ACK")),
                null, TestOwners.OWNER);
        String ruleId = s.code() + "-R-0001";
        // PROPOSER without ack -> RULES_NOT_ACKNOWLEDGED; after ack -> succeeds!
        assertThatThrownBy(() -> writes.propose(PROPOSER, new RuleProposeCommand(Scenario.uuid(), s.projectId(),
                s.code(), "CHANGE", ruleId, "Updated title only", null, null, null, null, null, null, null,
                Scenario.REASON)))
                .isInstanceOfSatisfying(TransitionException.class,
                        e -> assertThat(e.code()).isEqualTo(TransitionCode.RULES_NOT_ACKNOWLEDGED));
        writes.ack(PROPOSER, new RulesAckCommand(Scenario.uuid(), s.projectId(), 1L, pub1.rulesSha256()));
        // Partial CHANGE proposal fills missing fields from latest published version
        RuleProposeResult changeProp = writes.propose(PROPOSER, new RuleProposeCommand(Scenario.uuid(), s.projectId(),
                s.code(), "CHANGE", ruleId, "Updated title only", null, null, null, null, null, null, null,
                Scenario.REASON));
        // PUBLISHER has not acked rev 1 -> RULES_NOT_ACKNOWLEDGED on decide
        assertThatThrownBy(() -> writes.decide(PUBLISHER, new RuleDecideCommand(Scenario.uuid(), s.projectId(),
                changeProp.proposalId(), "ACCEPT", "Try decide without ack", 0L)))
                .isInstanceOfSatisfying(TransitionException.class,
                        e -> assertThat(e.code()).isEqualTo(TransitionCode.RULES_NOT_ACKNOWLEDGED));
        writes.ack(PUBLISHER, new RulesAckCommand(Scenario.uuid(), s.projectId(), 1L, pub1.rulesSha256()));

        // The owner edits the same rule in the drafts (origin_author=NULL): a delegate can no longer accept a proposal on it
        // (SESSION_NOT_GRANTED)
        s.stageDraft(s.code(), new DraftInput(ruleId, WorkRuleDraftAction.CHANGE, "MUST",
                List.of("BEFORE_COMPLETE"), "ALL", "PROCESS", null, "Quote 1", null, 10, "Owner edit", "First body"));
        assertThatThrownBy(() -> writes.decide(PUBLISHER, new RuleDecideCommand(Scenario.uuid(), s.projectId(),
                changeProp.proposalId(), "ACCEPT", "Try overwrite owner draft", 0L)))
                .isInstanceOfSatisfying(TrustException.class,
                        e -> assertThat(e.code()).isEqualTo(TrustCode.SESSION_NOT_GRANTED));

        // Owner publishes owner edit -> rule is now ver 2, making changeProp (base_ver_no=1) STALE -> VERSION_CONFLICT
        ownerPublish.publishAsOwner(s.code(), "Owner publishes ver 2", null, TestOwners.OWNER);
        var snap2 = read.readRules(s.projectId(), null, null, false, null, "json", null);
        writes.ack(PUBLISHER, new RulesAckCommand(Scenario.uuid(), s.projectId(), snap2.rulesRev(),
                snap2.rulesSha256()));
        assertThatThrownBy(() -> writes.decide(PUBLISHER, new RuleDecideCommand(Scenario.uuid(), s.projectId(),
                changeProp.proposalId(), "ACCEPT", "Try accept stale proposal", 0L)))
                .isInstanceOfSatisfying(ConflictException.class,
                        e -> assertThat(e.code()).isEqualTo(ConflictCode.VERSION_CONFLICT));

        // External overrides protection: project rule overriding shared rule cannot be decided by delegated session
        s.stageDraft(unlinked, new DraftInput(null, WorkRuleDraftAction.ADD, "MUST",
                List.of("GENERAL"), "ALL", "PROCESS", null, null, null, 10, "Shared rule", "Body"));
        ownerPublish.publishAsOwner(unlinked, "Publish shared rule", null, TestOwners.OWNER);
        String sharedRuleId = unlinked + "-R-0001";
        s.stageDraft(s.code(), new DraftInput(ruleId, WorkRuleDraftAction.CHANGE, "MUST",
                List.of("BEFORE_COMPLETE"), "ALL", "PROCESS", null, "Quote 1", sharedRuleId, 10, "Overriding rule",
                "Body"));
        ownerPublish.publishAsOwner(s.code(), "Publish overriding rule", null, TestOwners.OWNER);
        var snap3 = read.readRules(s.projectId(), null, null, false, null, "json", null);
        writes.ack(PROPOSER, new RulesAckCommand(Scenario.uuid(), s.projectId(), snap3.rulesRev(),
                snap3.rulesSha256()));
        writes.ack(PUBLISHER, new RulesAckCommand(Scenario.uuid(), s.projectId(), snap3.rulesRev(),
                snap3.rulesSha256()));
        RuleProposeResult overrideTargetProp = writes.propose(PROPOSER, new RuleProposeCommand(Scenario.uuid(),
                s.projectId(), s.code(), "RETIRE", ruleId, null, null, null, null, null, null, null, null,
                Scenario.REASON));
        assertThatThrownBy(() -> writes.decide(PUBLISHER, new RuleDecideCommand(Scenario.uuid(), s.projectId(),
                overrideTargetProp.proposalId(), "ACCEPT", "Try retire overriding rule", 0L)))
                .isInstanceOfSatisfying(TrustException.class,
                        e -> assertThat(e.code()).isEqualTo(TrustCode.SESSION_NOT_GRANTED));
        // Owner CAN decide it!
        ownerDrafts.decideProposalAsOwner(s.code(), overrideTargetProp.proposalId(), true, "Owner accepts retire", 0L,
                s.shownDraftRev(s.code()), TestOwners.OWNER);

        // Revoking RULE_PUBLISH immediately blocks next delegated call while keeping published revision intact
        grants.syncProjectScopes(new SyncCommand(PUBLISHER, s.projectId(), List.of("rule_propose"), null, null,
                s.shownGrants(PUBLISHER)), TestOwners.OWNER);
        assertThat(draftsRead.drafts(PUBLISHER, s.projectId())).as("what a session that may only propose reads")
                .satisfies(view -> assertThat(view.items()).isEmpty(), view -> assertThat(view.pendingProposals()).isEmpty(),
                        view -> assertThat(view.draftRev()).isNull());
        assertThatThrownBy(() -> writes.publish(PUBLISHER, new RulesPublishCommand(Scenario.uuid(), s.projectId(),
                s.shownDraftRev(s.code()), Scenario.REASON)))
                .isInstanceOfSatisfying(TrustException.class,
                        e -> assertThat(e.code()).isEqualTo(TrustCode.SESSION_NOT_GRANTED));
        assertThat(read.readRules(s.projectId(), null, null, false, null, "json", null).rulesRev())
                .isEqualTo(snap3.rulesRev());
    }
}
