// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.admin.MilestoneService;
import org.veridger.application.support.HeldTransaction;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.Parallel;
import org.veridger.application.support.Scenario;
import org.veridger.application.write.BatchOpInput;
import org.veridger.application.write.BatchService;
import org.veridger.application.write.LinkCommand;
import org.veridger.application.write.LinkService;
import org.veridger.application.write.WriteResult.SaveResult;
import org.veridger.testing.database.LockWaits;

/**
 * A batch edit of a milestone against a transaction that holds a criterion of that milestone. The order of the locks of a
 * batch is: the entities (Tiers 1..5, the criteria at Tier 5), then the grants (Tier 6). A criterion refers to its milestone
 * by the milestone id, so no edit of a milestone, a rename included, writes or locks a criterion row: a batch never holds a
 * grant row while it waits for a criterion row. Each race is made deterministic by the lock of the database: the
 * criterion is held by a transaction that stays open, and the test waits until the database shows the batch waiting for it,
 * or until the batch has ended without waiting. No test retries a deadlock.
 */
@VeridgerKind("INT")
@LedgerServiceTest
class MilestoneEditLockOrderTest {

    private static final String MILESTONE = "M-EDIT";

    /** What the batch did while the criterion was held: whether it waited for it, and the grant rows it held then. */
    private record Contention(boolean waited, List<Long> grantsHeldWhileWaiting) {
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8360")
    @Test
    @DisplayName("a batch edit that changes only the description of a milestone, and a rename of it, write no criterion of the milestone and so never wait for one while they hold grant rows; the criterion reads the new name through the milestone id")
    void descriptionEditHoldsNoGrantWhileACriterionOfTheMilestoneIsHeld(Scenario s) throws Exception {
        s.grant(Scenario.AUTHOR, s.projectId(), "milestone_update");
        SaveResult criterion = s.newCriterion("ed-1", MILESTONE, "C1");
        BatchService batch = s.bean(BatchService.class);

        Contention described = whileCriterionHeld(s, criterion.id(), () -> batch.batch(Scenario.AUTHOR, Scenario.uuid(),
                List.of(new BatchOpInput.Milestone(s.projectId(), MILESTONE, Scenario.REASON, false,
                        null, "described only", null, null, null, null, null, 0L))));

        assertThat(described.grantsHeldWhileWaiting())
                .as("the description edit held grant rows while it waited for the criterion (grant before criterion)")
                .isEmpty();
        assertThat(described.waited()).as("a description edit writes no criterion row, so it does not wait for one")
                .isFalse();
        assertThat(description(s)).isEqualTo("described only");
        assertThat(s.criterionMilestone(criterion.id())).isEqualTo(MILESTONE);

        // the rename changes the one milestone row: it neither writes nor waits for the criterion
        String milestoneId = s.criterion(criterion.id()).milestoneId();
        Contention renamed = whileCriterionHeld(s, criterion.id(), () -> batch.batch(Scenario.AUTHOR, Scenario.uuid(),
                List.of(new BatchOpInput.Milestone(s.projectId(), MILESTONE + "-2", Scenario.REASON, false,
                        s.criterion(criterion.id()).milestoneId(), null, null, null, null, null, null, 1L))));

        assertThat(renamed.waited()).as("a rename writes no criterion row, so it does not wait for one").isFalse();
        assertThat(renamed.grantsHeldWhileWaiting()).isEmpty();
        assertThat(s.criterion(criterion.id()).milestoneId()).isEqualTo(milestoneId);
        assertThat(s.criterionMilestone(criterion.id())).isEqualTo(MILESTONE + "-2");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8361")
    @Test
    @DisplayName("a batch of a criterion transition and a description edit of its milestone, against an unlink of another criterion of that milestone that pinned its criterion first, both end without a deadlock")
    void descriptionEditAndUnlinkOfAnotherCriterionDoNotDeadlock(Scenario s) throws Exception {
        s.grant(Scenario.AUTHOR, s.projectId(), "milestone_update");
        SaveResult unlinked = s.newCriterion("ul-1", MILESTONE, "C1");
        SaveResult moved = s.newCriterion("ul-2", MILESTONE, "C2");
        SaveResult task = s.newTask("unlinked task");
        LinkService links = s.bean(LinkService.class);
        links.link(Scenario.AUTHOR, new LinkCommand(Scenario.uuid(), "criterion_task", unlinked.id(), task.id(),
                Scenario.REASON, false));
        assertThat(criterionTaskLinks(s, unlinked.id())).isOne();
        BatchService batch = s.bean(BatchService.class);

        // removing the link: first the lock of its criterion, held until the batch has run against it, then the removal itself
        CountDownLatch pinned = new CountDownLatch(1);
        CountDownLatch go = new CountDownLatch(1);
        AtomicInteger unlinkPid = new AtomicInteger();
        Future<?> unlink = Parallel.start(() -> s.ctx().tx(() -> {
            s.ctx().jdbc().sql("SELECT id FROM milestone_criterion WHERE id = :id FOR UPDATE").param("id", unlinked.id())
                    .query(String.class).single();
            unlinkPid.set(LockWaits.backendPid(s.ctx().jdbc()));
            pinned.countDown();
            try {
                if (!go.await(60, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("the unlink was not let go");
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("interrupted while the criterion was held", interrupted);
            }
            return links.link(Scenario.AUTHOR, new LinkCommand(Scenario.uuid(), "criterion_task", unlinked.id(),
                    task.id(), Scenario.REASON, true));
        }));
        assertThat(pinned.await(60, TimeUnit.SECONDS)).isTrue();
        Future<?> edit = Parallel.start(() -> batch.batch(Scenario.AUTHOR, Scenario.uuid(), List.of(
                new BatchOpInput.Transition("criterion", moved.id(), 1L, "ACTIVE", Scenario.REASON, null, null, null,
                        null),
                new BatchOpInput.Milestone(s.projectId(), MILESTONE, Scenario.REASON, false, null,
                        "described with a move", null, null, null, null, null, 0L))));
        await().atMost(Duration.ofSeconds(30)).pollInterval(Duration.ofMillis(10))
                .until(() -> edit.isDone() || LockWaits.waitingFor(s.ctx().jdbc(), unlinkPid.get()) > 0);
        go.countDown();

        // a failure of either (a deadlock aborts one of them) fails the test with its cause
        edit.get(60, TimeUnit.SECONDS);
        unlink.get(60, TimeUnit.SECONDS);
        assertThat(s.criterion(moved.id()).state().name()).isEqualTo("ACTIVE");
        assertThat(description(s)).isEqualTo("described with a move");
        assertThat(criterionTaskLinks(s, unlinked.id())).isZero();
    }

    /**
     * Holds the criterion in a transaction that stays open, starts {@code batch}, and waits until the database shows the batch
     * waiting for the criterion or until the batch has ended; while it waits, reads the grant rows of the author that are
     * locked (from a third connection, which skips every locked row); then lets the criterion go and waits for the batch.
     */
    private static Contention whileCriterionHeld(Scenario s, String criterion, Runnable batch) throws Exception {
        List<@Nullable Long> grants = s.ctx().jdbc().sql("SELECT id FROM session_grant WHERE author_id = :author AND revoked_at IS NULL")
                .param("author", Scenario.AUTHOR).query(Long.class).list();
        assertThat(grants).isNotEmpty();
        HeldTransaction<String> holder = HeldTransaction.start(s.ctx(), () -> s.ctx().jdbc()
                .sql("SELECT id FROM milestone_criterion WHERE id = :id FOR UPDATE").param("id", criterion)
                .query(String.class).single());
        int holderPid = holder.awaitHeld();
        Future<?> running = Parallel.start(() -> {
            batch.run();
            return Boolean.TRUE;
        });
        await().atMost(Duration.ofSeconds(30)).pollInterval(Duration.ofMillis(10))
                .until(() -> running.isDone() || LockWaits.waitingFor(s.ctx().jdbc(), holderPid) > 0);
        boolean waited = !running.isDone();
        List<Long> held = List.of();
        if (waited) {
            List<@Nullable Long> free = Objects.requireNonNull(s.ctx().tx(() -> s.ctx().jdbc()
                    .sql("SELECT id FROM session_grant WHERE id IN (:ids) FOR UPDATE SKIP LOCKED").param("ids", grants)
                    .query(Long.class).list()));
            held = grants.stream().filter(Objects::nonNull).filter(row -> !free.contains(row)).toList();
        }
        holder.release();
        running.get(60, TimeUnit.SECONDS);
        return new Contention(waited, held);
    }

    private static @Nullable String description(Scenario s) {
        return s.bean(MilestoneService.class).list(s.projectId(), true).stream()
                .filter(m -> m.name().startsWith(MILESTONE)).findFirst().orElseThrow().description();
    }

    private static long criterionTaskLinks(Scenario s, String criterion) {
        return s.ctx().jdbc().sql("SELECT COUNT(*) FROM criterion_link WHERE criterion_id = ? AND task_id IS NOT NULL").param(criterion).query(Long.class).single();
    }
}
