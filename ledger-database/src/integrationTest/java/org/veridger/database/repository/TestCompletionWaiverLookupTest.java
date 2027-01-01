// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.database.support.DatabaseTest;
import org.veridger.database.support.LedgerTestContext;
import org.veridger.database.support.Seed;
import org.veridger.domain.model.HistoryEntry;
import org.veridger.domain.model.Issue;
import org.veridger.domain.model.Project;
import org.veridger.domain.rule.ActorAssurance;
import org.veridger.domain.rule.Channel;
import org.veridger.domain.rule.DeliverableTarget;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.HistoryOp;
import org.veridger.domain.rule.IssueStatus;
import org.veridger.domain.value.JsonDocument;
import org.veridger.domain.value.OperationKey;

/** The standing waivers of records by milestone, for any number of records and milestones. */
@VeridgerKind("INT")
@DatabaseTest
class TestCompletionWaiverLookupTest {

    private static final Instant T0 = Instant.parse("2026-12-10T09:00:00Z");

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10791")
    @Test
    @DisplayName("no milestone or no record reads nothing, and more than one chunk of milestones is read by one statement each "
            + "with the latest completion of every pair")
    void theMilestonesAreReadInChunks(LedgerTestContext ctx) {
        Seed seed = new Seed(ctx);
        Project project = seed.project();
        String pid = project.id().value();
        Issue issue = seed.issue(project, 1L, "waived twice", T0);
        String id = issue.id().value();
        String first = "ms-" + UUID.randomUUID();
        String last = "ms-" + UUID.randomUUID();
        ctx.txVoid(() -> {
            ctx.bean(MilestoneRepository.class).insert(pid, first, "1.0", "first");
            ctx.bean(MilestoneRepository.class).insert(pid, last, "2.0", "last");
        });
        TestCompletionWaiverRepository waivers = ctx.bean(TestCompletionWaiverRepository.class);
        complete(ctx, pid, id, List.of(first));
        transition(ctx, id, IssueStatus.RESOLVED, IssueStatus.OPEN);
        long latest = complete(ctx, pid, id, List.of(first, last));

        assertThat(ctx.tx(() -> waivers.latestOf(DeliverableTarget.ISSUE, List.of(id), List.of()))).isEmpty();
        assertThat(ctx.tx(() -> waivers.latestOf(DeliverableTarget.ISSUE, List.of(), List.of(first)))).isEmpty();

        List<String> milestones = new ArrayList<>();
        milestones.add(first);
        for (int i = 0; i < InLists.CHUNK_SIZE; i++) {
            milestones.add("ms-none-" + i);
        }
        milestones.add(last);
        ctx.spy().clear();
        Map<String, Map<String, TestCompletionWaiverRepository.Waiver>> found = ctx.tx(
                () -> waivers.latestOf(DeliverableTarget.ISSUE, List.of(id), milestones));

        assertThat(ctx.spy().statements()).filteredOn(sql -> sql.contains("FROM test_completion_waiver w")).hasSize(2);
        assertThat(found).containsOnlyKeys(first, last);
        assertThat(found.get(first).get(id).historyId()).isEqualTo(latest);
        assertThat(found.get(last).get(id).historyId()).isEqualTo(latest);
    }

    /** Resolves the issue with a waiver of the milestones; the number of the history row. */
    private static long complete(LedgerTestContext ctx, String project, String issue, List<String> milestones) {
        long historyId = transition(ctx, issue, IssueStatus.OPEN, IssueStatus.RESOLVED);
        TestCompletionWaiverRepository waivers = ctx.bean(TestCompletionWaiverRepository.class);
        LedgerTestContext.asVoid(Seed.ALICE, () -> ctx.txVoid(() -> {
            waivers.insert(new TestCompletionWaiverRepository.Waiver(historyId, project, DeliverableTarget.ISSUE, issue,
                    IssueStatus.RESOLVED.name(), milestones.getFirst(), 1, 1, 0, 0, 0, 0, "the rig is offline",
                    Seed.ALICE.value(), T0));
            waivers.insertMilestones(historyId, project, milestones);
        }));
        return historyId;
    }

    private static long transition(LedgerTestContext ctx, String issue, IssueStatus from, IssueStatus to) {
        long historyId = ctx.tx(() -> ctx.bean(IdAllocator.class).next(Counter.HISTORY));
        LedgerTestContext.asVoid(Seed.ALICE, () -> ctx.txVoid(() -> ctx.bean(HistoryRepository.class).insert(
                new HistoryEntry(historyId, T0, Seed.ALICE, Channel.AUTHOR.login(), ActorAssurance.DECLARED,
                        HistoryEntity.ISSUE, issue, HistoryOp.TRANSITION, from.name(), to.name(), JsonDocument.EMPTY_OBJECT,
                        null, "the issue changes state", null, null, null,
                        OperationKey.parse(UUID.randomUUID().toString()), null, null))));
        return historyId;
    }
}
