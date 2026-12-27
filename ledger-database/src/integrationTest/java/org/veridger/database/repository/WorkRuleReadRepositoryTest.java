// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.entry;
import static org.assertj.core.api.Assertions.tuple;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.database.repository.WorkRuleReadRepository.RuleVerRow;
import org.veridger.database.support.DatabaseTest;
import org.veridger.database.support.LedgerTestContext;
import org.veridger.database.support.Seed;
import org.veridger.domain.model.Project;
import org.veridger.domain.model.SessionGrant;
import org.veridger.domain.rule.Scope;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.Sha256;
import org.veridger.domain.workrule.RulesRevision;
import org.veridger.domain.workrule.WorkRuleDraftAction;
import org.veridger.domain.workrule.WorkRuleLevel;
import org.veridger.domain.workrule.WorkRulePhase;
import org.veridger.domain.workrule.WorkRuleProposalState;
import org.veridger.domain.workrule.WorkRuleProposalTarget;
import org.veridger.domain.workrule.WorkRuleRole;
import org.veridger.domain.workrule.WorkRuleSetKind;
import org.veridger.domain.workrule.WorkRuleSetState;

/** The reads of the work rules: their sets and the links of projects to them, the rules, their versions and the published revisions, the revision of a project, drafts, proposals and acknowledgements. */
@VeridgerKind("INT")
@DatabaseTest
class WorkRuleReadRepositoryTest {

    private static final Instant T0 = Instant.parse("2026-12-10T09:00:00.200000Z");
    private static final String OWNER = AuthorId.OWNER.value();

    private LedgerTestContext ctx;
    private WorkRuleReadRepository rules;
    private WorkRuleMutationRepository write;
    private Seed seed;
    private String pid;
    private String shared;
    private String everywhere;
    private String own;

    @BeforeEach
    void setUp(LedgerTestContext context) {
        ctx = context;
        rules = ctx.bean(WorkRuleReadRepository.class);
        write = ctx.bean(WorkRuleMutationRepository.class);
        seed = new Seed(ctx);
        Project project = seed.project();
        pid = project.id().value();
        shared = "S" + project.code().value() + "A";
        everywhere = "S" + project.code().value() + "B";
        own = "O" + project.code().value();
        ctx.txVoid(() -> {
            write.insertNamespace(shared, WorkRuleSetKind.SHARED);
            write.insertSharedSet(shared, "Shared rules");
            write.insertNamespace(everywhere, WorkRuleSetKind.SHARED);
            write.insertSharedSet(everywhere, "Rules of every project");
            write.updateSetAllProjects(everywhere, true);
            write.insertNamespace(own, WorkRuleSetKind.PROJECT);
            write.insertProjectSet(own, pid, "Rules of the project");
        });
    }

    private void rule(String ruleId, String setCode, long verNo, int sortOrder, List<WorkRulePhase> phases) {
        ctx.txVoid(() -> {
            if (verNo == 1) {
                write.insertRule(ruleId, setCode, 1, WorkRuleSetState.ACTIVE);
            } else {
                write.updateRulePointer(ruleId, verNo, WorkRuleSetState.ACTIVE);
            }
            write.insertRuleVer(new RuleVerRow(ruleId, setCode, verNo, WorkRuleLevel.MUST, WorkRuleRole.AUTHOR, "PROCESS",
                    null, null, null, sortOrder, phases, ruleId + " v" + verNo, "the body of " + ruleId, OWNER,
                    T0.plusSeconds(verNo)));
        });
    }

    private void revision(String setCode, long revNo, Map<String, Long> items) {
        ctx.txVoid(() -> {
            write.insertSetRev(setCode, revNo, Sha256.ofText(setCode + revNo).hex(), OWNER, T0.plusSeconds(10 * revNo), "rev " + revNo,
                    revNo == 2);
            items.forEach((rule, ver) -> write.insertSetRevItem(setCode, revNo, rule, ver));
        });
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7495")
    @Test
    @DisplayName("the sets are found by code, the set of a project by its project, the shared ones and those of every active project "
            + "apart; a project links to sets in its order")
    void setsAndTheirLinks() {
        String second = shared + "2";
        ctx.txVoid(() -> {
            write.insertNamespace(second, WorkRuleSetKind.SHARED);
            write.insertSharedSet(second, "Second shared");
            write.insertSetLink(pid, second, 1);
            write.insertSetLink(pid, shared, 2);
            write.insertSetLink(seed.project().id().value(), shared, 1);
        });

        assertThat(rules.findSet(own)).get().extracting(WorkRuleReadRepository.SetRow::kind, WorkRuleReadRepository.SetRow::projectId,
                WorkRuleReadRepository.SetRow::state).containsExactly(WorkRuleSetKind.PROJECT, pid, WorkRuleSetState.ACTIVE);
        assertThat(rules.findProjectSet(pid)).map(WorkRuleReadRepository.SetRow::setCode).contains(own);
        assertThat(rules.findProjectSet(seed.project().id().value())).isEmpty();
        assertThat(rules.listSets()).extracting(WorkRuleReadRepository.SetRow::setCode).contains(shared, everywhere, own, second);
        assertThat(rules.listSharedSets()).extracting(WorkRuleReadRepository.SetRow::setCode).contains(shared, everywhere, second)
                .doesNotContain(own);
        assertThat(rules.listAllProjectsSets()).extracting(WorkRuleReadRepository.SetRow::setCode).contains(everywhere)
                .doesNotContain(shared, own);
        assertThat(rules.linkedSetsOfProject(pid)).extracting(WorkRuleReadRepository.LinkedSetRow::setCode)
                .containsExactly(second, shared);
        String other = seed.project().id().value();
        assertThat(rules.linkedSetsOfProjects(List.of(pid, other))).containsExactlyInAnyOrder(
                new WorkRuleReadRepository.LinkedSetRow(pid, second, 1), new WorkRuleReadRepository.LinkedSetRow(pid, shared, 2),
                new WorkRuleReadRepository.LinkedSetRow(other, shared, 1));
        assertThat(rules.projectSets(List.of(pid, other))).containsOnlyKeys(pid)
                .hasEntrySatisfying(pid, set -> assertThat(set.setCode()).isEqualTo(own));
        assertThat(rules.linkedProjectsOfSet(shared)).hasSize(2).extracting(WorkRuleReadRepository.LinkedSetRow::projectId)
                .contains(pid);
        assertThat(rules.linkedProjectCountsOfSets(List.of(shared, second, own))).containsOnly(entry(shared, 2), entry(second, 1));
        assertThat(rules.allProjectIds()).contains(pid);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7496")
    @Test
    @DisplayName("a rule points to its latest version; its versions read back with their phases in canonical order; the rules of a "
            + "set are by id")
    void rulesAndTheirVersions() {
        String first = own + "-WR-0001";
        String second = own + "-WR-0002";
        rule(second, own, 1, 1, List.of(WorkRulePhase.GENERAL));
        rule(first, own, 1, 2, List.of(WorkRulePhase.BEFORE_RELEASE, WorkRulePhase.BEFORE_COMPLETE));
        rule(first, own, 2, 2, List.of(WorkRulePhase.BEFORE_REVIEW));

        assertThat(rules.findRule(first)).contains(new WorkRuleReadRepository.RuleRow(first, own, 2, WorkRuleSetState.ACTIVE, 1));
        assertThat(rules.findRule("none")).isEmpty();
        assertThat(rules.rulesOfSet(own)).extracting(WorkRuleReadRepository.RuleRow::ruleId).containsExactly(first, second);
        assertThat(rules.findRuleVer(first, 1)).get().satisfies(ver -> {
            assertThat(ver.phases()).containsExactly(WorkRulePhase.BEFORE_COMPLETE, WorkRulePhase.BEFORE_RELEASE);
            assertThat(ver.title()).isEqualTo(first + " v1");
            assertThat(ver.createdAt()).isEqualTo(T0.plusSeconds(1));
        });
        assertThat(rules.findLatestRuleVer(first)).map(WorkRuleReadRepository.RuleVerRow::verNo).contains(2L);
        assertThat(rules.findRuleVer(first, 3)).isEmpty();
        assertThat(rules.findLatestRuleVer("none")).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7497")
    @Test
    @DisplayName("the revisions of a set are the newest first; one is found by number; the rules of a revision are in their sort order, "
            + "and of no revision there are none")
    void theRevisionsOfASet() {
        String first = own + "-WR-0001";
        String second = own + "-WR-0002";
        rule(first, own, 1, 2, List.of(WorkRulePhase.GENERAL));
        rule(second, own, 1, 1, List.of(WorkRulePhase.GENERAL));
        revision(own, 1, Map.of(first, 1L));
        revision(own, 2, Map.of(first, 1L, second, 1L));

        assertThat(rules.latestSetRev(own)).get().extracting(WorkRuleReadRepository.SetRevRow::revNo,
                WorkRuleReadRepository.SetRevRow::delegated, WorkRuleReadRepository.SetRevRow::publishedAt)
                .containsExactly(2L, true, T0.plusSeconds(20));
        assertThat(rules.latestSetRev(shared)).isEmpty();
        assertThat(rules.findSetRev(own, 1)).get().extracting(WorkRuleReadRepository.SetRevRow::reason, WorkRuleReadRepository.SetRevRow::delegated)
                .containsExactly("rev 1", false);
        assertThat(rules.findSetRev(own, 3)).isEmpty();
        assertThat(rules.setRevisions(own)).extracting(WorkRuleReadRepository.SetRevRow::revNo).containsExactly(2L, 1L);
        assertThat(rules.rulesOfSetRev(own, 2)).extracting(WorkRuleReadRepository.RuleVerRow::ruleId).containsExactly(second, first);
        assertThat(rules.rulesOfSetRev(own, 0)).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7498")
    @Test
    @DisplayName("the head of a project names its revision; the revision holds its sets in their position and their rules; a "
            + "project without a revision has none")
    void theRevisionOfAProject() {
        String first = own + "-WR-0001";
        String other = shared + "-WR-0001";
        rule(first, own, 1, 1, List.of(WorkRulePhase.GENERAL));
        rule(other, shared, 1, 1, List.of(WorkRulePhase.GENERAL));
        revision(own, 1, Map.of(first, 1L));
        revision(shared, 1, Map.of(other, 1L));
        String sha = Sha256.ofText("project rev 1").hex();
        ctx.txVoid(() -> {
            write.insertHead(pid, new RulesRevision(1, sha));
            write.insertProjectRev(pid, 1, sha, T0);
            write.insertProjectRevSet(pid, 1, 0, shared, 1, Sha256.ofText(shared + 1).hex());
            write.insertProjectRevSet(pid, 1, 1, own, 1, Sha256.ofText(own + 1).hex());
        });

        assertThat(rules.findHead(pid)).contains(new WorkRuleReadRepository.HeadRow(pid, 1, sha, 0));
        assertThat(rules.findHead(seed.project().id().value())).isEmpty();
        assertThat(rules.findAllHeads()).containsEntry(pid, new WorkRuleReadRepository.HeadRow(pid, 1, sha, 0));
        assertThat(rules.compositionOf(pid, 1)).extracting(WorkRuleReadRepository.RevSetRow::pos, WorkRuleReadRepository.RevSetRow::setCode)
                .containsExactly(tuple(0, shared), tuple(1, own));
        assertThat(rules.compositionOf(pid, 0)).isEmpty();
        assertThat(rules.rulesOfProjectRev(pid, 1)).extracting(WorkRuleReadRepository.RuleVerRow::ruleId).containsExactly(other, first);
        assertThat(rules.rulesOfProjectRev(pid, 0)).isEmpty();
        assertThat(rules.countActiveRulesInProjectRev(pid, 1)).isEqualTo(2);
        assertThat(rules.countActiveRulesInProjectRev(pid, 0)).isZero();
        assertThat(rules.sentinelValue()).isNotNegative();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7499")
    @Test
    @DisplayName("the proposals of a set and of a project are the newest first, all or in one state; a draft of a set is listed in its "
            + "order and found by its rule")
    void proposalsAndDrafts() {
        String target = own + "-WR-0001";
        rule(target, own, 1, 1, List.of(WorkRulePhase.GENERAL));
        ctx.txVoid(() -> {
            write.insertProposal(own + "-RP-0001", pid, own, new WorkRuleProposalTarget(WorkRuleDraftAction.ADD, null,
                    null), WorkRuleLevel.SHOULD, WorkRuleRole.ALL, "PROCESS", null, null, null, "add a rule", "its body",
                    List.of(WorkRulePhase.GENERAL), "we need it", "claude:alice", T0);
            write.insertProposal(own + "-RP-0002", pid, own, new WorkRuleProposalTarget(WorkRuleDraftAction.RETIRE, target,
                    1L), null, null, null, null, null, null, null, null, null, "obsolete", "codex:bob", T0.plusSeconds(5));
            write.insertDraft(own + "-WR-0002", own, WorkRuleDraftAction.ADD, WorkRuleLevel.MAY, WorkRuleRole.REVIEWER,
                    "PROCESS", null, null, null, 2, "a draft", "draft body", List.of(WorkRulePhase.BEFORE_REVIEW),
                    "claude:alice", own + "-RP-0001");
            write.insertDraft(target, own, WorkRuleDraftAction.CHANGE, WorkRuleLevel.MUST, WorkRuleRole.AUTHOR, "PROCESS",
                    null, null, null, 1, "changed", "changed body", List.of(WorkRulePhase.GENERAL), "claude:alice", null);
        });
        WorkRuleReadRepository.ProposalRow retire = rules.findProposal(own + "-RP-0002").orElseThrow();
        assertThat(ctx.tx(() -> write.decideProposal(retire.proposalId(), WorkRuleProposalState.REJECTED, OWNER, T0.plusSeconds(60),
                "keep it", retire.version()))).isTrue();

        assertThat(retire.phases()).isEmpty();
        assertThat(retire.baseVerNo()).isEqualTo(1L);
        assertThat(rules.findProposal(own + "-RP-0001")).get().satisfies(add -> {
            assertThat(add.phases()).containsExactly(WorkRulePhase.GENERAL);
            assertThat(add.state()).isEqualTo(WorkRuleProposalState.PENDING);
            assertThat(add.baseVerNo()).isNull();
        });
        assertThat(rules.findProposal("none")).isEmpty();
        assertThat(rules.proposalsOfSet(own, null)).extracting(WorkRuleReadRepository.ProposalRow::proposalId)
                .containsExactly(own + "-RP-0002", own + "-RP-0001");
        assertThat(rules.proposalsOfSet(own, WorkRuleProposalState.REJECTED)).singleElement().satisfies(rejected -> {
            assertThat(rejected.decidedBy()).isEqualTo(OWNER);
            assertThat(rejected.decisionReason()).isEqualTo("keep it");
        });
        assertThat(rules.proposalsOfProject(pid, WorkRuleProposalState.PENDING)).extracting(WorkRuleReadRepository.ProposalRow::proposalId)
                .containsExactly(own + "-RP-0001");
        assertThat(rules.draftsOfSet(own)).extracting(WorkRuleReadRepository.DraftRow::ruleId).containsExactly(target, own + "-WR-0002");
        assertThat(rules.findDraft(own + "-WR-0002")).get().extracting(WorkRuleReadRepository.DraftRow::originProposalId,
                WorkRuleReadRepository.DraftRow::phases).containsExactly(own + "-RP-0001", List.of(WorkRulePhase.BEFORE_REVIEW));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7500")
    @Test
    @DisplayName("an acknowledgement is found for its project, author and revision; the latest one per author is the highest revision")
    void acknowledgements() {
        WorkRuleAckRepository acks = ctx.bean(WorkRuleAckRepository.class);
        ctx.txVoid(() -> {
            acks.insertAckIfAbsent(pid, "claude:alice", new RulesRevision(1, Sha256.ofText("r1").hex()), T0);
            acks.insertAckIfAbsent(pid, "claude:alice", new RulesRevision(2, Sha256.ofText("r2").hex()), T0.plusSeconds(5));
            acks.insertAckIfAbsent(pid, "codex:bob", new RulesRevision(1, Sha256.ofText("r1").hex()), T0.plusSeconds(1));
        });

        assertThat(rules.hasAck(pid, "claude:alice", 2)).isTrue();
        assertThat(rules.hasAck(pid, "codex:bob", 2)).isFalse();
        assertThat(rules.findAck(pid, "codex:bob", 1)).contains(new WorkRuleReadRepository.AckRow(pid, "codex:bob", 1,
                Sha256.ofText("r1").hex(), T0.plusSeconds(1)));
        assertThat(rules.latestAckRev(pid, "claude:alice")).hasValue(2);
        assertThat(rules.latestAckRev(pid, "user:nobody")).isEmpty();
        assertThat(rules.latestAcksOfProject(pid)).extracting(WorkRuleReadRepository.AckRow::authorId, WorkRuleReadRepository.AckRow::revNo)
                .containsExactly(tuple("claude:alice", 2L), tuple("codex:bob", 1L));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10304")
    @Test
    @DisplayName("the authors who have yet to acknowledge the present rules are counted for every project in one read: each author once, "
            + "by a live grant only, and none for a project whose revision holds no rule")
    void unacknowledgedAuthorsOfEveryProject() {
        String rule = shared + "-WR-0001";
        rule(rule, shared, 1, 1, List.of(WorkRulePhase.GENERAL));
        revision(shared, 1, Map.of(rule, 1L));
        revision(everywhere, 1, Map.of());
        String acknowledged = seed.project().id().value();
        String behind = seed.project().id().value();
        String withoutRules = seed.project().id().value();
        String unpublished = seed.project().id().value();
        present(pid, 1, shared);
        present(acknowledged, 1, shared);
        present(behind, 2, shared);
        present(withoutRules, 1, everywhere);
        Instant ended = T0.plusSeconds(5);
        for (String project : List.of(pid, acknowledged, behind, withoutRules, unpublished)) {
            grant(Seed.ALICE, project, Scope.READ, null);
            grant(Seed.ALICE, project, Scope.ISSUE_CREATE, null);
            grant(Seed.BOB, project, Scope.READ, ended);
        }
        WorkRuleAckRepository acks = ctx.bean(WorkRuleAckRepository.class);
        ctx.txVoid(() -> List.of(acknowledged, behind).forEach(project -> acks.insertAckIfAbsent(project, Seed.ALICE.value(),
                new RulesRevision(1, Sha256.ofText("r1").hex()), T0)));

        assertThat(rules.unackedAuthorCounts(T0.plusSeconds(1))).as("both grants are live")
                .containsEntry(pid, 2).containsEntry(acknowledged, 1).containsEntry(behind, 2)
                .doesNotContainKeys(withoutRules, unpublished);
        assertThat(rules.unackedAuthorCounts(ended)).as("the grant of one author has ended")
                .containsEntry(pid, 1).containsEntry(behind, 1).doesNotContainKeys(acknowledged, withoutRules, unpublished);
    }

    /** Makes {@code revNo} the present revision of the project, of the first revision of one set. */
    private void present(String project, long revNo, String setCode) {
        String sha = Sha256.ofText(project + revNo).hex();
        ctx.txVoid(() -> {
            write.insertHead(project, new RulesRevision(revNo, sha));
            write.insertProjectRev(project, revNo, sha, T0);
            write.insertProjectRevSet(project, revNo, 0, setCode, 1, Sha256.ofText(setCode + 1).hex());
        });
    }

    private void grant(AuthorId author, String project, Scope scope, @Nullable Instant expiresAt) {
        ctx.txVoid(() -> ctx.bean(SessionGrantRepository.class).insert(SessionGrant.issue(
                ctx.bean(IdAllocator.class).next(Counter.SESSION_GRANT), author, ProjectId.of(project), scope, AuthorId.OWNER, T0,
                expiresAt, null)));
    }
}
