// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;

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
import org.veridger.application.admin.MilestoneService;
import org.veridger.application.admin.MilestoneService.ReadMilestone;
import org.veridger.application.support.Expect;
import org.veridger.application.support.HeldTransaction;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.Scenario;
import org.veridger.application.write.BatchOpInput;
import org.veridger.application.write.BatchService;
import org.veridger.application.write.WriteResult.MilestoneResult;
import org.veridger.database.repository.MilestoneRepository;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.ErrorCode;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.MilestoneStatus;
import org.veridger.testing.TestOwners;

/**
 * A change of a milestone is made only from the version that its author read: one that was decided before somebody else changed the
 * milestone is refused, leaves the earlier change as it is and writes no row.
 */
@VeridgerKind("INT")
@LedgerServiceTest
class MilestoneVersionTest {

    /** The changes of a milestone itself that an author asks for in a batch. */
    enum Edit {
        NAME {
            @Override
            BatchOpInput.Milestone of(Scenario s, String id, @Nullable Long version) {
                return edit(s, id, "renamed", null, null, version);
            }
        },
        DESCRIPTION {
            @Override
            BatchOpInput.Milestone of(Scenario s, String id, @Nullable Long version) {
                return edit(s, id, null, "described", null, version);
            }
        },
        PLACE {
            @Override
            BatchOpInput.Milestone of(Scenario s, String id, @Nullable Long version) {
                return edit(s, id, null, null, "last", version);
            }
        };

        abstract BatchOpInput.Milestone of(Scenario s, String id, @Nullable Long version);
    }

    private static BatchOpInput.Milestone edit(Scenario s, String id, @Nullable String name, @Nullable String description,
            @Nullable String moveTo, @Nullable Long version) {
        return new BatchOpInput.Milestone(s.projectId(), name, Scenario.REASON, false, id, description, null, null, null, null,
                moveTo, version);
    }

    private static List<MilestoneResult> batch(Scenario s, BatchOpInput... ops) {
        return s.bean(BatchService.class).batch(Scenario.AUTHOR, Scenario.uuid(), List.of(ops)).results().stream()
                .map(MilestoneResult.class::cast).toList();
    }

    private static MilestoneService milestones(Scenario s) {
        return s.bean(MilestoneService.class);
    }

    private static String added(Scenario s, String name) {
        milestones(s).add(s.projectId(), name, null);
        return s.bean(MilestoneRepository.class).find(s.projectId(), name).orElseThrow().id();
    }

    private static MilestoneRepository.Stored stored(Scenario s, String id) {
        return s.bean(MilestoneRepository.class).findById(s.projectId(), id).orElseThrow();
    }

    /** Lets somebody else describe the milestone, and answers the milestone as it was read before that. */
    private static ReadMilestone readBeforeAChange(Scenario s, String id) {
        ReadMilestone read = s.readMilestone(id);
        milestones(s).update(s.projectId(), read, stored(s, id).name(), "by somebody else");
        return read;
    }

    /** The rows that a change of a milestone adds to: the history and the audit of the owner. */
    private static List<Long> written(Scenario s) {
        return List.of(s.historyCount(), s.ownerAuditCountForSubject(s.projectId()));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10098")
    @Test
    @DisplayName("an edit in the console that was read before somebody else changed the milestone is refused, and so is one without a version; neither changes or records anything")
    void anEditOfTheConsoleNeedsTheVersionThatIsThere(Scenario s) {
        String id = added(s, "Spring");
        ReadMilestone stale = readBeforeAChange(s, id);
        MilestoneRepository.Stored changed = stored(s, id);
        List<Long> before = written(s);

        var refused = Expect.failure(() -> milestones(s).update(s.projectId(), stale, "Summer", null), ConflictCode.VERSION_CONFLICT);
        assertThat(refused.args()).containsExactly("milestone", "Spring", "0", "1");
        // also a form that asks for what is there already
        Expect.fails(() -> milestones(s).update(s.projectId(), stale, changed.name(), changed.description()),
                ConflictCode.VERSION_CONFLICT);
        Expect.refused(() -> milestones(s).update(s.projectId(), new ReadMilestone(id, null), "Summer", null), "version",
                ValidationReason.REQUIRED_TO_EDIT);
        assertThat(stored(s, id)).isEqualTo(changed);
        assertThat(written(s)).isEqualTo(before);

        milestones(s).update(s.projectId(), s.readMilestone(id), "Summer", null);
        assertThat(stored(s, id)).satisfies(row -> {
            assertThat(row.name()).isEqualTo("Summer");
            assertThat(row.version()).isEqualTo(changed.version() + 1);
        });
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10099")
    @ParameterizedTest
    @EnumSource(MilestoneStatus.class)
    @DisplayName("a change of the status that was read before somebody else changed the milestone is refused, also when the milestone has that status, and so is one without a version")
    void aChangeOfTheStatusNeedsTheVersionThatIsThere(MilestoneStatus target, Scenario s) {
        String id = added(s, "Spring");
        ReadMilestone stale = readBeforeAChange(s, id);
        MilestoneRepository.Stored changed = stored(s, id);
        List<Long> before = written(s);

        Expect.fails(() -> milestones(s).changeStatus(s.projectId(), stale, target, true, TestOwners.OWNER),
                ConflictCode.VERSION_CONFLICT);
        Expect.refused(() -> milestones(s).changeStatus(s.projectId(), new ReadMilestone(id, null), target, true, TestOwners.OWNER),
                "version", ValidationReason.REQUIRED_TO_EDIT);
        assertThat(stored(s, id)).isEqualTo(changed);
        assertThat(written(s)).isEqualTo(before);

        boolean changes = target != MilestoneStatus.ACTIVE;
        assertThat(milestones(s).changeStatus(s.projectId(), s.readMilestone(id), target, true, TestOwners.OWNER)).isEqualTo(changes);
        assertThat(stored(s, id).status()).isEqualTo(target);
        assertThat(stored(s, id).version()).isEqualTo(changed.version() + (changes ? 1 : 0));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10100")
    @Test
    @DisplayName("a change of the status of several milestones changes none of them when one was changed after it was read, or is named without a version")
    void aBulkChangeWithOneStaleMilestoneChangesNone(Scenario s) {
        String untouched = added(s, "Spring");
        String other = added(s, "Summer");
        ReadMilestone read = s.readMilestone(untouched);
        ReadMilestone stale = readBeforeAChange(s, other);
        List<Long> before = written(s);

        var refused = Expect.failure(() -> milestones(s).changeStatuses(s.projectId(), List.of(read, stale), MilestoneStatus.CLOSED,
                true, TestOwners.OWNER), ConflictCode.VERSION_CONFLICT);
        assertThat(refused.args()).as("the milestone that was changed").contains("Summer");
        Expect.refused(() -> milestones(s).changeStatuses(s.projectId(), List.of(read, new ReadMilestone(other, null)),
                MilestoneStatus.CLOSED, true, TestOwners.OWNER), "version", ValidationReason.REQUIRED_TO_EDIT);
        assertThat(List.of(stored(s, untouched).status(), stored(s, other).status())).containsOnly(MilestoneStatus.ACTIVE);
        assertThat(stored(s, untouched).version()).isZero();
        assertThat(written(s)).isEqualTo(before);

        assertThat(milestones(s).changeStatuses(s.projectId(), List.of(read, s.readMilestone(other)), MilestoneStatus.CLOSED, true,
                TestOwners.OWNER).changed()).containsExactlyInAnyOrder("Spring", "Summer");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10101")
    @ParameterizedTest
    @EnumSource
    @DisplayName("an author's new name, description or place that was read before somebody else changed the milestone is refused, and so is one without a version; with the version that is there it is made and the answer gives the next one")
    void anEditOfAnAuthorNeedsTheVersionThatIsThere(Edit edit, Scenario s) {
        s.grant(Scenario.AUTHOR, s.projectId(), "milestone_update");
        String id = added(s, "Spring");
        added(s, "Summer");
        long stale = Objects.requireNonNull(readBeforeAChange(s, id).version());
        MilestoneRepository.Stored changed = stored(s, id);
        List<Long> before = written(s);

        Expect.fails(() -> batch(s, edit.of(s, id, stale)), ConflictCode.VERSION_CONFLICT);
        Expect.refused(() -> batch(s, edit.of(s, id, null)), "ops[0].expected_version", ValidationReason.REQUIRED_TO_EDIT);
        assertThat(stored(s, id)).isEqualTo(changed);
        assertThat(written(s)).isEqualTo(before);

        MilestoneResult made = batch(s, edit.of(s, id, changed.version())).getFirst();
        assertThat(made.version()).isEqualTo(changed.version() + 1).isEqualTo(stored(s, id).version());
        assertThat(stored(s, id)).isNotEqualTo(changed);
        assertThat(s.historyCount()).isEqualTo(before.getFirst() + 1);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10102")
    @Test
    @DisplayName("a description of a milestone that is named by its name needs the version too, and a new milestone takes none")
    void aMilestoneNamedByItsNameNeedsTheVersion(Scenario s) {
        s.grant(Scenario.AUTHOR, s.projectId(), "milestone_create", "milestone_update");
        String id = added(s, "Spring");

        Expect.refused(() -> batch(s, new BatchOpInput.Milestone(s.projectId(), "Spring", Scenario.REASON, false, "described", null,
                null)), "ops[0].expected_version", ValidationReason.REQUIRED_TO_EDIT);
        Expect.refused(() -> batch(s, new BatchOpInput.Milestone(s.projectId(), "Summer", Scenario.REASON, true, null, null, null, null,
                null, null, null, 0L)), "ops[0].expected_version", ValidationReason.EXISTS_ONLY_FOR, "edit");

        assertThat(stored(s, id).description()).isNull();
        assertThat(s.bean(MilestoneRepository.class).find(s.projectId(), "Summer")).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10103")
    @Test
    @DisplayName("linking and unlinking records needs no version and leaves the version of the milestone; a version that is given all the same has to be the one that is there")
    void linksNeedNoVersion(Scenario s) {
        s.grant(Scenario.AUTHOR, s.projectId(), "milestone_update");
        String id = added(s, "Spring");
        long stale = Objects.requireNonNull(readBeforeAChange(s, id).version());
        long version = stored(s, id).version();
        var task = new BatchOpInput.MilestoneItems(null, null, List.of(s.newTask("a task of the milestone").id()));

        MilestoneResult linked = batch(s, links(s, id, task, null, null)).getFirst();
        assertThat(linked.linked()).isEqualTo(1);
        assertThat(linked.version()).isEqualTo(version);
        Expect.fails(() -> batch(s, links(s, id, null, task, stale)), ConflictCode.VERSION_CONFLICT);
        assertThat(batch(s, links(s, id, null, task, version)).getFirst().unlinked()).isEqualTo(1);
        assertThat(stored(s, id).version()).isEqualTo(version);
    }

    private static BatchOpInput.Milestone links(Scenario s, String id, BatchOpInput.@Nullable MilestoneItems link,
            BatchOpInput.@Nullable MilestoneItems unlink, @Nullable Long version) {
        return new BatchOpInput.Milestone(s.projectId(), null, Scenario.REASON, false, id, null, link, unlink, null, null, null,
                version);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10104")
    @Test
    @DisplayName("a move raises the version of the milestone that is moved and of no milestone that makes room for it; a new name with a move raises it once")
    void aMoveRaisesTheVersionOfTheMovedMilestoneOnly(Scenario s) {
        s.grant(Scenario.AUTHOR, s.projectId(), "milestone_update");
        String first = added(s, "Spring");
        String second = added(s, "Summer");
        String third = added(s, "Autumn");

        MilestoneResult moved = batch(s, edit(s, third, "Fall", null, "first", 0L)).getFirst();

        assertThat(moved.sortOrder()).isEqualTo(1);
        assertThat(moved.version()).isEqualTo(1);
        assertThat(stored(s, third).version()).isEqualTo(1);
        assertThat(List.of(stored(s, first), stored(s, second))).allSatisfy(row -> assertThat(row.version()).isZero())
                .extracting(MilestoneRepository.Stored::sortOrder).containsExactly(2L, 3L);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10105")
    @Test
    @DisplayName("two changes of one milestone in a batch each give the version that the change before leaves; with the version from before the batch nothing of it is done")
    void changesOfOneBatchCountTheVersionUp(Scenario s) {
        s.grant(Scenario.AUTHOR, s.projectId(), "milestone_update");
        String id = added(s, "Spring");

        Expect.fails(() -> batch(s, edit(s, id, "Summer", null, null, 0L), edit(s, id, null, "described", null, 0L)),
                ConflictCode.VERSION_CONFLICT);
        assertThat(stored(s, id).name()).isEqualTo("Spring");

        assertThat(batch(s, edit(s, id, "Summer", null, null, 0L), edit(s, id, null, "described", null, 1L)))
                .extracting(MilestoneResult::version).containsExactly(1L, 2L);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10106")
    @Test
    @DisplayName("of an owner and an author who change the milestone that both read at the same time, the first is done and the second is refused")
    void ofTwoSimultaneousChangesTheFirstIsKept(Scenario s) throws Exception {
        s.grant(Scenario.AUTHOR, s.projectId(), "milestone_update");
        String id = added(s, "Spring");
        ReadMilestone read = s.readMilestone(id);
        HeldTransaction<String> project = HeldTransaction.start(s.ctx(), () -> s.ctx().jdbc()
                .sql("SELECT id FROM project WHERE id = :id FOR UPDATE").param("id", s.projectId()).query(String.class).single());

        HeldTransaction.Met<Optional<ErrorCode>, Optional<ErrorCode>> met = project.commitBeforeBoth(
                () -> Expect.outcome(() -> milestones(s).update(s.projectId(), read, "Summer", "by the owner")),
                () -> Expect.outcome(() -> batch(s, edit(s, id, null, "by the author", null, read.version()))));

        assertThat(met.first()).as("the owner").isEmpty();
        assertThat(met.second()).as("the author").contains(ConflictCode.VERSION_CONFLICT);
        assertThat(stored(s, id)).satisfies(row -> {
            assertThat(row.name()).isEqualTo("Summer");
            assertThat(row.description()).isEqualTo("by the owner");
            assertThat(row.version()).isEqualTo(1);
        });
        assertThat(s.history(HistoryEntity.MILESTONE, id)).as("its creation and the change of the owner").hasSize(2);
    }
}
