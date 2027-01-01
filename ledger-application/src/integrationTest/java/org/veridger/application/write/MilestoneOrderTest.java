// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionTemplate;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.gate.ProjectPinner;
import org.veridger.application.history.ChangeSet;
import org.veridger.application.support.Expect;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.Parallel;
import org.veridger.application.support.Scenario;
import org.veridger.application.write.WriteResult.MilestoneResult;
import org.veridger.database.repository.MilestoneRepository;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.ValidationCode;
import org.veridger.domain.error.ValidationIssue;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.HistoryEntry;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.HistoryOp;
import org.veridger.domain.value.ProjectId;
import org.veridger.testing.database.LockWaits;

/**
 * The order of the milestones of a project through {@code ledger_batch(op=milestone)}: a new milestone is placed last, a move
 * places one milestone before or after another (by id) or first or last and numbers the project from 1 again, and every
 * creation, edit and move is one history row of the milestone. Concurrent creations and moves of one project are serialized by
 * the project row (Tier 1); the races are made deterministic by the lock of the database.
 */
@VeridgerKind("INT")
@LedgerServiceTest
class MilestoneOrderTest {

    private static BatchOpInput.Milestone create(Scenario s, String name) {
        return new BatchOpInput.Milestone(s.projectId(), name, Scenario.REASON, true, null, null, null, null, null, null,
                null, null);
    }

    private static BatchOpInput.Milestone move(Scenario s, @Nullable String id, @Nullable String before,
            @Nullable String after, @Nullable String to) {
        return move(s, id, before, after, to, id == null ? null : s.readMilestone(id).version());
    }

    private static BatchOpInput.Milestone move(Scenario s, @Nullable String id, @Nullable String before,
            @Nullable String after, @Nullable String to, @Nullable Long version) {
        return new BatchOpInput.Milestone(s.projectId(), null, Scenario.REASON, null, id, null, null, null, before, after,
                to, version);
    }

    private static MilestoneResult run(Scenario s, BatchOpInput.Milestone op) {
        return run(s, Scenario.uuid(), op);
    }

    private static MilestoneResult run(Scenario s, String key, BatchOpInput.Milestone op) {
        return (MilestoneResult) s.bean(BatchService.class).batch(Scenario.AUTHOR, key, List.of(op)).results()
                .getFirst();
    }

    /** The ids of the milestones of the project from the first (sort order 1) to the last; the values must have no gap. */
    private static List<String> order(Scenario s, String project) {
        List<MilestoneRepository.Placement> placed = s.bean(MilestoneRepository.class).placements(project);
        for (int i = 0; i < placed.size(); i++) {
            assertThat(placed.get(i).sortOrder()).as(placed.get(i).name()).isEqualTo(i + 1L);
        }
        return placed.stream().map(MilestoneRepository.Placement::id).toList();
    }

    private static List<String> made(Scenario s, String... names) {
        List<String> ids = new ArrayList<>();
        for (String name : names) {
            ids.add(run(s, create(s, name)).milestoneId());
        }
        return ids;
    }

    private static void grant(Scenario s) {
        s.grant(Scenario.AUTHOR, s.projectId(), "milestone_create");
        s.grant(Scenario.AUTHOR, s.projectId(), "milestone_update");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8904")
    @Test
    @DisplayName("MSO-09: a new milestone is placed last with its sort order in the answer and a MILESTONE CREATE row; moves before, after, first and last renumber the project 1..n, answer the new place and write one MILESTONE EDIT row of the moved milestone only; a MILESTONE row cannot be corrected (CANNOT_BE_SAVED on history_id)")
    void createsArePlacedLastAndMovesRenumberThePlaces(Scenario s) {
        grant(s);
        List<String> ids = made(s, "a", "b", "c", "d");
        String a = ids.get(0);
        String b = ids.get(1);
        String c = ids.get(2);
        String d = ids.get(3);
        assertThat(order(s, s.projectId())).containsExactly(a, b, c, d);
        List<HistoryEntry> created = s.history(HistoryEntity.MILESTONE, d);
        assertThat(created).singleElement().satisfies(row -> {
            assertThat(row.op()).isEqualTo(HistoryOp.CREATE);
            assertThat(row.projectId()).isEqualTo(s.projectId());
        });
        ChangeSet creation = s.changes(Objects.requireNonNull(created.getFirst().id()));
        assertThat(creation.entries().get("name").after()).isEqualTo("d");
        assertThat(creation.entries().get("sort_order").after()).isEqualTo("4");
        // a row of a milestone is not corrected: a new operation on the milestone changes it
        ValidationIssue corrected = Expect.firstIssue(Expect.failure(() -> s.bean(CorrectService.class).correct(
                Scenario.AUTHOR, CorrectCommand.of(Scenario.uuid(), created.getFirst().id(), Scenario.REASON)),
                ValidationCode.VALIDATION_FAILED));
        assertThat(corrected.path()).isEqualTo("history_id");
        assertThat(corrected.reason()).isEqualTo(ValidationReason.CANNOT_BE_SAVED);

        MilestoneResult moved = run(s, move(s, d, a, null, null));
        assertThat(moved.sortOrder()).isEqualTo(1L);
        assertThat(order(s, s.projectId())).containsExactly(d, a, b, c);
        run(s, move(s, a, null, c, null));
        assertThat(order(s, s.projectId())).containsExactly(d, b, c, a);
        run(s, move(s, a, null, null, "first"));
        assertThat(order(s, s.projectId())).containsExactly(a, d, b, c);
        run(s, move(s, a, null, null, "last"));
        assertThat(order(s, s.projectId())).containsExactly(d, b, c, a);
        // a move to the place it holds changes nothing and writes no row
        int rows = s.history(HistoryEntity.MILESTONE, a).size();
        run(s, move(s, a, null, c, null));
        assertThat(order(s, s.projectId())).containsExactly(d, b, c, a);
        assertThat(s.history(HistoryEntity.MILESTONE, a)).hasSize(rows);

        List<HistoryEntry> moves = s.history(HistoryEntity.MILESTONE, a);
        ChangeSet last = s.changes(Objects.requireNonNull(moves.getLast().id()));
        assertThat(moves.getLast().op()).isEqualTo(HistoryOp.EDIT);
        assertThat(last.entries().get("sort_order").before()).isEqualTo("1");
        assertThat(last.entries().get("sort_order").after()).isEqualTo("4");
        assertThat(last.entries().get("position").after()).isEqualTo("last");
        // the milestones pushed aside by the moves have their creation row only
        assertThat(s.history(HistoryEntity.MILESTONE, b)).hasSize(1);
        assertThat(s.history(HistoryEntity.MILESTONE, c)).hasSize(1);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8905")
    @Test
    @DisplayName("MSO-10: a move takes exactly one of move_before_id, move_after_id and move_to (first or last), by the id of a milestone of the same project other than itself; with create it, an anchor or a milestone_id is EXISTS_ONLY_FOR edit; an edit without an id or a name is REQUIRED; a CLOSED milestone can be moved")
    void aMoveNamesExactlyOneOtherMilestoneOfTheProject(Scenario s) {
        grant(s);
        List<String> ids = made(s, "x1", "x2");
        String first = ids.get(0);
        String second = ids.get(1);
        String other = s.otherProject();
        s.grant(Scenario.AUTHOR, other, "milestone_create");
        String foreign = run(s, new BatchOpInput.Milestone(other, "y", Scenario.REASON, true, null, null, null, null, null,
                null, null, null)).milestoneId();

        assertThat(issue(s, move(s, first, second, second, null)).reason()).isEqualTo(ValidationReason.MUST_BE_EXACTLY_ONE_OF);
        assertThat(issue(s, move(s, first, null, second, "first")).reason()).isEqualTo(ValidationReason.MUST_BE_EXACTLY_ONE_OF);
        ValidationIssue self = issue(s, move(s, first, first, null, null));
        assertThat(self.path()).isEqualTo("ops[0].move_before_id");
        assertThat(self.reason()).isEqualTo(ValidationReason.MUST_DIFFER_FROM);
        assertThat(issue(s, move(s, first, null, null, "middle")).reason()).isEqualTo(ValidationReason.UNKNOWN_VALUE);
        var unknown = Expect.failure(() -> run(s, move(s, first, null, foreign, null)), LookupCode.NOT_FOUND);
        assertThat(unknown.args()).containsExactly("milestone", foreign);
        ValidationIssue withCreate = issue(s, new BatchOpInput.Milestone(s.projectId(), "x3", Scenario.REASON, true,
                null, null, null, null, null, null, "first", null));
        assertThat(withCreate.path()).isEqualTo("ops[0].move_to");
        assertThat(withCreate.reason()).isEqualTo(ValidationReason.EXISTS_ONLY_FOR);
        ValidationIssue anchorWithCreate = issue(s, new BatchOpInput.Milestone(s.projectId(), "x3", Scenario.REASON, true,
                null, null, null, null, null, first, null, null));
        assertThat(anchorWithCreate.path()).isEqualTo("ops[0].move_after_id");
        assertThat(anchorWithCreate.reason()).isEqualTo(ValidationReason.EXISTS_ONLY_FOR);
        ValidationIssue idWithCreate = issue(s, new BatchOpInput.Milestone(s.projectId(), "x3", Scenario.REASON, true,
                first, null, null, null, null, null, null, null));
        assertThat(idWithCreate.path()).isEqualTo("ops[0].milestone_id");
        assertThat(idWithCreate.reason()).isEqualTo(ValidationReason.EXISTS_ONLY_FOR);
        ValidationIssue selfAfter = issue(s, move(s, first, null, first, null));
        assertThat(selfAfter.path()).isEqualTo("ops[0].move_after_id");
        assertThat(selfAfter.reason()).isEqualTo(ValidationReason.MUST_DIFFER_FROM);
        // an edit names its milestone by id or by name
        ValidationIssue unnamed = issue(s, move(s, null, null, null, "first"));
        assertThat(unnamed.path()).isEqualTo("ops[0].name");
        assertThat(unnamed.reason()).isEqualTo(ValidationReason.REQUIRED);
        assertThat(order(s, s.projectId())).containsExactly(first, second);

        s.bean(org.veridger.application.admin.MilestoneService.class).changeStatus(s.projectId(), s.readMilestone(second),
                org.veridger.domain.rule.MilestoneStatus.CLOSED, org.veridger.testing.TestOwners.OWNER);
        run(s, move(s, second, null, null, "first"));
        assertThat(order(s, s.projectId())).containsExactly(second, first);
    }

    private static ValidationIssue issue(Scenario s, BatchOpInput.Milestone op) {
        return Expect.firstIssue(Expect.failure(() -> run(s, op), ValidationCode.VALIDATION_FAILED));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8906")
    @Test
    @DisplayName("MSO-11: the same operationKey with the same move is replayed, and with another move is OPERATION_CONFLICT: the digest of the receipt holds milestone_id and the move")
    void theReceiptOfAMoveHoldsTheMove(Scenario s) {
        grant(s);
        List<String> ids = made(s, "r1", "r2", "r3");
        String key = Scenario.uuid();
        MilestoneResult first = run(s, key, move(s, ids.get(2), null, null, "first", 0L));
        MilestoneResult replayed = run(s, key, move(s, ids.get(2), null, null, "first", 0L));
        assertThat(replayed).isEqualTo(first);
        assertThat(order(s, s.projectId())).containsExactly(ids.get(2), ids.get(0), ids.get(1));

        Expect.fails(() -> run(s, key, move(s, ids.get(2), null, null, "last", 0L)), ConflictCode.OPERATION_CONFLICT);
        Expect.fails(() -> run(s, key, move(s, ids.get(1), null, null, "first", 0L)), ConflictCode.OPERATION_CONFLICT);
        Expect.fails(() -> run(s, key, move(s, ids.get(2), ids.get(1), null, null, 0L)), ConflictCode.OPERATION_CONFLICT);
        assertThat(order(s, s.projectId())).containsExactly(ids.get(2), ids.get(0), ids.get(1));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8907")
    @Test
    @DisplayName("MSO-12: a creation that comes while a move holds the project waits for it and is placed after the renumbered milestones: the places stay 1..n+1 without a gap or a duplicate")
    void aCreationDuringAMoveIsPlacedAfterIt(Scenario s) throws Exception {
        grant(s);
        List<String> ids = made(s, "c1", "c2", "c3");
        String project = s.projectId();
        CountDownLatch moved = new CountDownLatch(1);
        CountDownLatch proceed = new CountDownLatch(1);
        AtomicInteger holder = new AtomicInteger();
        // the move runs in a transaction that stays open after it renumbered the project
        Future<Boolean> move = Parallel.start(() -> {
            s.bean(TransactionTemplate.class).executeWithoutResult(_ -> {
                run(s, move(s, ids.get(2), null, null, "first"));
                holder.set(LockWaits.backendPid(s.ctx().jdbc()));
                moved.countDown();
                await(proceed);
            });
            return Boolean.TRUE;
        });
        assertThat(moved.await(60, TimeUnit.SECONDS)).isTrue();
        Future<MilestoneResult> creation = Parallel.start(() -> run(s, create(s, "c4")));
        // the creation waits for the project row the move holds
        try {
            LockWaits.awaitWaitingFor(s.ctx().jdbc(), holder.get());
        } finally {
            proceed.countDown();
        }
        move.get(60, TimeUnit.SECONDS);
        MilestoneResult created = creation.get(60, TimeUnit.SECONDS);

        assertThat(created.sortOrder()).isEqualTo(4L);
        assertThat(order(s, project)).containsExactly(ids.get(2), ids.get(0), ids.get(1), created.milestoneId());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8908")
    @Test
    @DisplayName("MSO-13: a move and a creation of the milestone of the project both pin the project row before any milestone row: a move waits for an open transaction that pinned the project and then completes without a deadlock")
    void aMoveWaitsForThePinOfTheProject(Scenario s) throws Exception {
        grant(s);
        List<String> ids = made(s, "l1", "l2");
        CountDownLatch pinned = new CountDownLatch(1);
        CountDownLatch proceed = new CountDownLatch(1);
        AtomicInteger holder = new AtomicInteger();
        Future<Boolean> owner = Parallel.start(() -> {
            s.bean(TransactionTemplate.class).executeWithoutResult(_ -> {
                s.bean(ProjectPinner.class).pin(ProjectId.of(s.projectId()));
                holder.set(LockWaits.backendPid(s.ctx().jdbc()));
                pinned.countDown();
                await(proceed);
                // the holder then changes a milestone row itself: a move that held that row would deadlock here
                s.ctx().jdbc().sql("UPDATE milestone SET description = 'held' WHERE project_id = :p AND id = :id")
                        .param("p", s.projectId()).param("id", ids.get(1)).update();
            });
            return Boolean.TRUE;
        });
        assertThat(pinned.await(60, TimeUnit.SECONDS)).isTrue();
        Future<MilestoneResult> move = Parallel.start(() -> run(s, move(s, ids.get(1), null, null, "first")));
        try {
            LockWaits.awaitWaitingFor(s.ctx().jdbc(), holder.get());
        } finally {
            proceed.countDown();
        }
        owner.get(60, TimeUnit.SECONDS);
        assertThat(move.get(60, TimeUnit.SECONDS).sortOrder()).isEqualTo(1L);
        assertThat(order(s, s.projectId())).containsExactly(ids.get(1), ids.get(0));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8909")
    @Test
    @DisplayName("MSO-16: the owner adds a milestone at the console (placed last, one MILESTONE CREATE row of the owner) and renames it by its id (one MILESTONE EDIT row); an edit that changes nothing writes no row; an unknown id is NOT_FOUND")
    void theOwnerConsoleWritesTheRowsOfTheMilestone(Scenario s) {
        grant(s);
        made(s, "o1");
        org.veridger.application.admin.MilestoneService service = s.bean(
                org.veridger.application.admin.MilestoneService.class);
        service.add(s.projectId(), "o2", "by the owner");
        MilestoneRepository.Stored added = s.bean(MilestoneRepository.class).find(s.projectId(), "o2").orElseThrow();
        assertThat(added.sortOrder()).isEqualTo(2L);
        List<HistoryEntry> rows = s.history(HistoryEntity.MILESTONE, added.id());
        assertThat(rows).singleElement().satisfies(row -> {
            assertThat(row.op()).isEqualTo(HistoryOp.CREATE);
            assertThat(row.authorId().value()).isEqualTo(org.veridger.domain.value.AuthorId.OWNER.value());
            assertThat(row.reason()).isEqualTo(ConsoleMilestoneHistory.MILESTONE_REASON);
        });
        assertThat(s.changes(Objects.requireNonNull(rows.getFirst().id())).entries().get("description").after())
                .isEqualTo("by the owner");

        service.update(s.projectId(), s.readMilestone(added.id()), "o2-renamed", "by the owner");
        rows = s.history(HistoryEntity.MILESTONE, added.id());
        assertThat(rows).hasSize(2);
        ChangeSet renamed = s.changes(Objects.requireNonNull(rows.getLast().id()));
        assertThat(renamed.entries()).containsOnlyKeys("name");
        assertThat(renamed.entries().get("name").before()).isEqualTo("o2");
        service.update(s.projectId(), s.readMilestone(added.id()), "o2-renamed", "by the owner");
        assertThat(s.history(HistoryEntity.MILESTONE, added.id())).hasSize(2);
        var unknown = Expect.failure(() -> service.update(s.projectId(), s.readMilestone("no-such-id"), "x", null), LookupCode.NOT_FOUND);
        assertThat(unknown.args()).containsExactly("milestone", "no-such-id");
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(60, TimeUnit.SECONDS)) {
                throw new IllegalStateException("not let go on");
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(interrupted);
        }
    }
}
