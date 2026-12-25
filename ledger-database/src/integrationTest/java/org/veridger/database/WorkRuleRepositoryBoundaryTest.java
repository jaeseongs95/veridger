// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.database.repository.Counter;
import org.veridger.database.repository.HistoryRepository;
import org.veridger.database.repository.IdAllocator;
import org.veridger.database.repository.WorkRuleAckRepository;
import org.veridger.database.repository.WorkRuleMutationRepository;
import org.veridger.database.repository.WorkRuleReadRepository;
import org.veridger.database.repository.WorkRuleReadRepository.AckRow;
import org.veridger.database.repository.WorkRuleReadRepository.ProposalRow;
import org.veridger.database.repository.WorkRuleReadRepository.RuleVerRow;
import org.veridger.database.repository.WorkRuleReadRepository.SetRow;
import org.veridger.database.repository.WorkRuleReadRepository.WaiverRow;
import org.veridger.database.support.DatabaseTest;
import org.veridger.database.support.LedgerDatabaseExtension;
import org.veridger.database.support.LedgerTestContext;
import org.veridger.database.support.SchemaFiles;
import org.veridger.database.support.Seed;
import org.veridger.domain.model.HistoryEntry;
import org.veridger.domain.model.Project;
import org.veridger.domain.rule.ActorAssurance;
import org.veridger.domain.rule.DeliverableTarget;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.HistoryOp;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.JsonDocument;
import org.veridger.domain.value.OperationKey;
import org.veridger.domain.workrule.RulesRevision;
import org.veridger.domain.workrule.WorkRuleDraftAction;
import org.veridger.domain.workrule.WorkRuleLevel;
import org.veridger.domain.workrule.WorkRulePhase;
import org.veridger.domain.workrule.WorkRuleProposalState;
import org.veridger.domain.workrule.WorkRuleProposalTarget;
import org.veridger.domain.workrule.WorkRuleRole;
import org.veridger.domain.workrule.WorkRuleSetKind;
import org.veridger.domain.workrule.WorkRuleSetState;
import org.veridger.testplatform.database.TestSql;

/**
 * Direct PostgreSQL boundary tests for {@link WorkRuleReadRepository} and {@link WorkRuleMutationRepository},
 * covering zero/missing lookups, conditional lock returns, acknowledgements, waivers, and proposal filters.
 */
@VeridgerKind("INT")
@DatabaseTest
@ExtendWith(LedgerDatabaseExtension.class)
class WorkRuleRepositoryBoundaryTest {

    private static final Instant NOW = Instant.parse("2026-12-13T00:00:00Z");

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0321")
    @Test
    @DisplayName("WorkRuleReadRepository and WorkRuleMutationRepository handle missing rows, rev-0 guards, acks, waivers, and proposals")
    void readAndMutationRepositoryBoundaries(LedgerTestContext ctx) {
        WorkRuleReadRepository read = ctx.bean(WorkRuleReadRepository.class);
        WorkRuleMutationRepository mut = ctx.bean(WorkRuleMutationRepository.class);
        WorkRuleAckRepository ackRepo = ctx.bean(WorkRuleAckRepository.class);
        HistoryRepository history = ctx.bean(HistoryRepository.class);
        JdbcClient jdbc = TestSql.client(ctx.pool());

        Seed seed = new Seed(ctx);
        Project project = seed.project();
        String projectId = project.id().value();
        String setCode = project.code().value();
        for (String sql : SchemaFiles.statements("__work_rules.sql", "wrf_src")) {
            jdbc.sql(sql).update();
        }

        // ProposalRow compact ctor normalizes null phases to empty list
        ProposalRow nullPhasesRow = new ProposalRow(setCode + "-P-0099", projectId, setCode,
                WorkRuleDraftAction.RETIRE, setCode + "-R-0001", 1L, null, null, null, null, null, null, null, null,
                null, "Retire proposal reason", WorkRuleProposalState.PENDING, "claude:s1", NOW, null, null, null, 0L);
        assertThat(nullPhasesRow.phases()).isEmpty();

        // Missing / rev-0 / empty-collection read guards
        assertThat(read.countActiveRulesInProjectRev(projectId, 0L)).isZero();
        assertThat(read.rulesOfSetRev(setCode, 0L)).isEmpty();
        assertThat(read.compositionOf(projectId, 0L)).isEmpty();
        assertThat(read.rulesOfProjectRev(projectId, 0L)).isEmpty();
        assertThat(read.findRuleVer("NOSUCH-R-0001", 1L)).isEmpty();
        assertThat(read.findLatestRuleVer("NOSUCH-R-0001")).isEmpty();
        assertThat(read.latestAckRevsForAuthor(null, "claude:s1")).isEmpty();
        assertThat(read.latestAckRevsForAuthor(List.of(), "claude:s1")).isEmpty();
        assertThat(read.findAck(projectId, "claude:s1", 1L)).isEmpty();
        assertThat(read.findWaiver(999_999L)).isEmpty();
        assertThat(read.latestAckRev(projectId, "claude:s1")).isEmpty();

        // Conditional locks & mutations return false on non-existent targets
        assertThat(mut.lockSet("NOSUCHSET")).isFalse();
        assertThat(mut.lockSetForDraft("NOSUCHSET")).isFalse();
        assertThat(mut.lockSetExpectingDraftRev("NOSUCHSET", 0L)).isFalse();
        assertThat(mut.lockHead("no-such-project")).isFalse();
        assertThat(mut.updateSetLinkOrder(projectId, "NOSUCHSET", 10)).isFalse();
        assertThat(mut.deleteSetLink(projectId, "NOSUCHSET")).isFalse();
        assertThat(mut.updateDraft(setCode + "-R-9999", setCode, WorkRuleDraftAction.ADD, WorkRuleLevel.MUST,
                WorkRuleRole.ALL, "PROCESS", null, null, null, 10, "T", "B", List.of(WorkRulePhase.GENERAL),
                null, null)).isFalse();
        assertThat(mut.deleteDraft(setCode + "-R-9999", setCode)).isFalse();

        // Insert a shared set with allProjects=true and verify listSets returns both PROJECT and SHARED sets
        String globalCode = "G" + setCode;
        mut.insertNamespace(globalCode, WorkRuleSetKind.SHARED);
        mut.insertSharedSet(globalCode, "Global Direct");
        mut.updateSetAllProjects(globalCode, true);
        List<SetRow> allSets = read.listSets();
        assertThat(allSets).extracting(SetRow::setCode).contains(setCode, globalCode);
        assertThat(read.findSet(globalCode)).isPresent().get().extracting(SetRow::allProjects).isEqualTo(true);

        // Duplicate set link returns false
        assertThat(mut.insertSetLink(projectId, globalCode, 10)).isTrue();
        assertThat(mut.insertSetLink(projectId, globalCode, 20)).isFalse();
        assertThat(mut.updateSetLinkOrder(projectId, globalCode, 30)).isTrue();
        assertThat(mut.deleteSetLink(projectId, globalCode)).isTrue();

        // Insert ADD draft, update ADD draft (ref_rule_id stays null), then delete it
        String draftId = setCode + "-R-0001";
        mut.insertDraft(draftId, setCode, WorkRuleDraftAction.ADD, WorkRuleLevel.MUST, WorkRuleRole.ALL, "PROCESS", null,
                null, null, 10, "Draft title", "Draft body", List.of(WorkRulePhase.GENERAL), null, null);
        assertThat(mut.updateDraft(draftId, setCode, WorkRuleDraftAction.ADD, WorkRuleLevel.SHOULD, WorkRuleRole.AUTHOR,
                "QUALITY", null, null, null, 20, "Updated title", "Updated body",
                List.of(WorkRulePhase.BEFORE_COMPLETE), null, null)).isTrue();
        assertThat(read.findDraft(draftId)).isPresent().get().satisfies(d -> {
            assertThat(d.refRuleId()).isNull();
            assertThat(d.title()).isEqualTo("Updated title");
        });
        assertThat(mut.deleteDraft(draftId, setCode)).isTrue();

        // Insert proposals with null phases and empty phases, query proposalsOfProject(null & state), decide & stale conflict
        String prop1 = setCode + "-P-0001";
        String prop2 = setCode + "-P-0002";
        mut.insertProposal(prop1, projectId, setCode, new WorkRuleProposalTarget(WorkRuleDraftAction.ADD, null, null),
                WorkRuleLevel.MUST, WorkRuleRole.ALL, "PROCESS", null, null, null, "Prop 1", "Body 1", null,
                "Proposal 1 reason", "claude:s1", NOW);
        mut.insertProposal(prop2, projectId, setCode, new WorkRuleProposalTarget(WorkRuleDraftAction.ADD, null, null),
                WorkRuleLevel.SHOULD, WorkRuleRole.ALL, "PROCESS", null, null, null, "Prop 2", "Body 2", List.of(),
                "Proposal 2 reason", "claude:s1", NOW.plusSeconds(1));
        assertThat(read.proposalsOfProject(projectId, null)).hasSize(2);
        assertThat(read.proposalsOfProject(projectId, WorkRuleProposalState.PENDING)).hasSize(2);
        assertThat(mut.decideProposal(prop1, WorkRuleProposalState.REJECTED, "user:owner", NOW.plusSeconds(2),
                "Rejected by owner", 99L)).isFalse();
        assertThat(mut.decideProposal(prop1, WorkRuleProposalState.REJECTED, "user:owner", NOW.plusSeconds(2),
                "Rejected by owner", 0L)).isTrue();
        assertThat(read.proposalsOfProject(projectId, WorkRuleProposalState.REJECTED)).hasSize(1);

        // Publish rule + rev 1 so acks & ruleVer reads return non-empty results
        mut.insertRule(draftId, setCode, 1L, WorkRuleSetState.ACTIVE);
        mut.insertRuleVer(new RuleVerRow(draftId, setCode, 1L, WorkRuleLevel.MUST, WorkRuleRole.ALL, "PROCESS", null, null,
                null, 10, List.of(WorkRulePhase.GENERAL), "Published", "Body", "user:owner", NOW));
        mut.insertSetRev(setCode, 1L, "a".repeat(64), "user:owner", NOW, "initial publish", false);
        mut.insertSetRevItem(setCode, 1L, draftId, 1L);
        mut.insertProjectRev(projectId, 1L, "b".repeat(64), NOW);
        mut.insertProjectRevSet(projectId, 1L, 0, setCode, 1L, "a".repeat(64));
        mut.updateHead(projectId, new RulesRevision(1L, "b".repeat(64)));

        assertThat(read.findRuleVer(draftId, 1L)).isPresent();
        assertThat(read.findLatestRuleVer(draftId)).isPresent();
        assertThat(read.countActiveRulesInProjectRev(projectId, 1L)).isEqualTo(1);
        assertThat(read.rulesOfSetRev(setCode, 1L)).hasSize(1);

        // Acknowledgements: insert, findAck, latestAcksOfProject, latestAckRev, latestAckRevsForAuthor
        assertThat(ackRepo.insertAckIfAbsent(projectId, "claude:s1", new RulesRevision(1L, "b".repeat(64)), NOW)).isTrue();
        assertThat(ackRepo.insertAckIfAbsent(projectId, "claude:s1", new RulesRevision(1L, "b".repeat(64)), NOW)).isFalse();
        assertThat(read.findAck(projectId, "claude:s1", 1L)).isPresent().get().satisfies(ack -> {
            assertThat(ack.revNo()).isEqualTo(1L);
            assertThat(ack.sha256()).isEqualTo("b".repeat(64));
        });
        List<AckRow> latestAcks = read.latestAcksOfProject(projectId);
        assertThat(latestAcks).singleElement().satisfies(a -> assertThat(a.authorId()).isEqualTo("claude:s1"));
        assertThat(read.latestAckRev(projectId, "claude:s1")).hasValue(1L);
        assertThat(read.latestAckRevsForAuthor(List.of(projectId), "claude:s1")).containsEntry(projectId, 1L);

        // Waivers: insert history entry then waiver, read via findWaiver and waiversOfTarget
        AuthorId author = AuthorId.of("claude:s1");
        IdAllocator ids = ctx.bean(IdAllocator.class);
        long historyId = ctx.tx(() -> ids.next(Counter.HISTORY));
        HistoryEntry histEntry = LedgerTestContext.as(author,
                () -> history.insert(new HistoryEntry(historyId, NOW, author, "author", ActorAssurance.DECLARED,
                        HistoryEntity.TASK, setCode + "-T-0001", HistoryOp.TRANSITION, "ACTIVE", "COMPLETED",
                        JsonDocument.EMPTY_OBJECT, JsonDocument.EMPTY_OBJECT, "Completion transition with waiver",
                        null, null, null, OperationKey.parse(UUID.randomUUID().toString()),
                        null, null, null, projectId)));
        long entryId = Objects.requireNonNull(histEntry.id(), "histEntry.id");
        ackRepo.insertWaiver(entryId, projectId, DeliverableTarget.TASK, setCode + "-T-0001", "COMPLETED", 1L,
                draftId + "@v1", "Waived for repository boundary test", "claude:s1", NOW);
        WaiverRow waiver = read.findWaiver(entryId).orElseThrow();
        assertThat(waiver.targetId()).isEqualTo(setCode + "-T-0001");
        assertThat(waiver.missingRules()).isEqualTo(draftId + "@v1");
        assertThat(read.waiversOfTarget(DeliverableTarget.TASK, setCode + "-T-0001")).hasSize(1);
    }
}
