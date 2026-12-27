// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.admin.MilestoneService;
import org.veridger.application.support.Fields;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.Scenario;
import org.veridger.application.support.TestRuns;
import org.veridger.application.write.BatchOpInput;
import org.veridger.application.write.BatchService;
import org.veridger.application.write.LinkCommand;
import org.veridger.application.write.LinkService;
import org.veridger.application.write.SaveCommand;
import org.veridger.application.write.SaveService;
import org.veridger.application.write.TestCaseSaveCommand;
import org.veridger.application.write.TestSyncCommand;
import org.veridger.application.write.TestSyncService;
import org.veridger.database.repository.TestScopeDropRepository;
import org.veridger.database.repository.TestScopeDropRepository.Drop;
import org.veridger.database.repository.TestScopeRepository;
import org.veridger.database.repository.TestScopeRepository.Owner;

/**
 * An author may take a test case out before it is met. The work and the milestone that lose it then show who did it, when and why,
 * so the reviewer can ask for it back.
 */
@VeridgerKind("INT")
@LedgerServiceTest
class DroppedCasesTest {

    private static final String MILESTONE = "18.1.0";
    private static final String WHY = "The export that this case checks is gone";

    /** The ways in which a case leaves the scope of work; all but the first two take it out of the count of the milestone too. */
    enum Way {
        RULE(false) {
            @Override
            void takeOut(Scenario s, String task, String milestoneId, String caseId) {
                s.bean(BatchService.class).batch(Scenario.AUTHOR, Scenario.uuid(), List.of(exclude(s, task, caseId, WHY)));
            }
        },
        TAGS(false) {
            @Override
            void takeOut(Scenario s, String task, String milestoneId, String caseId) {
                edit(s, caseId, List.of(TestRuns.tag(s, "other")), null);
            }
        },
        RETIRED(true) {
            @Override
            void takeOut(Scenario s, String task, String milestoneId, String caseId) {
                edit(s, caseId, null, "RETIRED");
            }
        },
        UNLINKED(true) {
            @Override
            void takeOut(Scenario s, String task, String milestoneId, String caseId) {
                s.bean(LinkService.class).link(Scenario.AUTHOR, new LinkCommand(Scenario.uuid(), "test_case_milestone", caseId,
                        milestoneId, WHY, true));
            }
        },
        TURNED_OFF(true) {
            @Override
            void takeOut(Scenario s, String task, String milestoneId, String caseId) {
                s.bean(TestSyncService.class).sync(Scenario.AUTHOR, new TestSyncCommand(Scenario.uuid(), s.projectId(), null,
                        MILESTONE, null, null, "backend", List.of(TestRuns.test(s, "d::stays", false),
                                TestRuns.test(s, "d::goes", true)), "commit abc", WHY));
            }
        };

        private final boolean leavesTheMilestone;

        Way(boolean leavesTheMilestone) {
            this.leavesTheMilestone = leavesTheMilestone;
        }

        abstract void takeOut(Scenario s, String task, String milestoneId, String caseId);

        private static void edit(Scenario s, String caseId, @Nullable List<String> tags,
                @Nullable String state) {
            s.bean(TestSyncService.class).saveCase(Scenario.AUTHOR, new TestCaseSaveCommand(Scenario.uuid(), s.projectId(),
                    caseId, 0L, null, null, null, null, null, null, null, null, null, null, null, tags, state, null, null, WHY));
        }
    }

    private static BatchOpInput exclude(Scenario s, String task, String caseId, String reason) {
        return new BatchOpInput.TestLink(s.projectId(), "task", task, "add", null, null, "EXCLUDE", "CASE", caseId, null, null, reason);
    }

    private static String taskWithScope(Scenario s) {
        String task = s.bean(SaveService.class).save(Scenario.AUTHOR, new SaveCommand(Scenario.uuid(), "task", null, 0L,
                Fields.of(s.taskFields("scoped work")), Scenario.REASON, MILESTONE)).id();
        s.bean(BatchService.class).batch(Scenario.AUTHOR, Scenario.uuid(), List.of(TestRuns.rule(s, "task", task, null, "TAG",
                "d")));
        return task;
    }

    private static String milestoneId(Scenario s) {
        return s.bean(MilestoneService.class).list(s.projectId(), true).getFirst().id();
    }

    private static List<Drop> ofMilestone(Scenario s, String caseId) {
        return s.bean(TestScopeDropRepository.class).ofMilestone(milestoneId(s), List.of(caseId));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10070")
    @ParameterizedTest
    @EnumSource
    @DisplayName("an author takes a case out before it is met in any way: it leaves at once, and the work and the milestone keep who did it, when and why")
    void aCaseThatIsTakenOutStaysInSight(Way way, Scenario s) {
        TestRuns.enable(s, MILESTONE);
        TestRuns.sync(s, MILESTONE, "d::stays", "d::goes");
        String task = taskWithScope(s);
        String goes = TestRuns.caseId(s, "d::goes");
        String milestone = milestoneId(s);

        way.takeOut(s, task, milestone, goes);

        Owner owner = new Owner("TASK", task);
        assertThat(s.bean(TestScopeRepository.class).members(owner)).isEqualTo(Set.of(TestRuns.caseId(s, "d::stays")));
        Drop drop = new Drop(owner, goes, "d::goes", Scenario.AUTHOR, s.ctx().clock().instant(), WHY);
        assertThat(s.bean(TestScopeDropRepository.class).ofOwner(owner, s.projectId())).containsExactly(drop);
        Drop ofMilestone = new Drop(new Owner("MILESTONE", milestone), goes, "d::goes", Scenario.AUTHOR,
                s.ctx().clock().instant(), WHY);
        assertThat(ofMilestone(s, goes)).isEqualTo(way.leavesTheMilestone ? List.of(ofMilestone, drop) : List.of(drop));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10071")
    @Test
    @DisplayName("a case that was met when it left is not shown as dropped, and one that comes back is shown no more, by the work and by the milestone")
    void onlyWhatIsStillMissingIsShown(Scenario s) {
        TestRuns.enable(s, MILESTONE);
        TestRuns.sync(s, MILESTONE, "d::met", "d::unmet");
        String task = taskWithScope(s);
        String milestone = milestoneId(s);
        TestRuns.publish(s, MILESTONE, "PASS", "d::met");
        String unmet = TestRuns.caseId(s, "d::unmet");

        TestRuns.unlink(s, "d::met", milestone);
        TestRuns.unlink(s, "d::unmet", milestone);
        assertThat(TestRuns.dropped(s, "TASK", task)).containsExactly(unmet);
        assertThat(s.bean(TestScopeDropRepository.class).casePage(milestone, null, "", 10)).containsExactly(unmet);

        s.bean(LinkService.class).link(Scenario.AUTHOR, new LinkCommand(Scenario.uuid(), "test_case_milestone", unmet,
                milestone, Scenario.REASON, false));
        assertThat(TestRuns.dropped(s, "TASK", task)).isEmpty();
        assertThat(s.bean(TestScopeDropRepository.class).countOfMilestone(milestone)).isZero();

        // operations of one batch count together: out and in again is no drop, and out twice is one, by the last of them
        BatchOpInput out = exclude(s, task, unmet, "the first reason");
        BatchOpInput in = new BatchOpInput.TestLink(s.projectId(), "task", task, "remove", null, null, null, null, null, null, 2,
                Scenario.REASON);
        s.bean(BatchService.class).batch(Scenario.AUTHOR, Scenario.uuid(), List.of(out, in));
        assertThat(TestRuns.dropped(s, "TASK", task)).isEmpty();
        s.bean(BatchService.class).batch(Scenario.AUTHOR, Scenario.uuid(), List.of(out, in, exclude(s, task, unmet, WHY)));
        assertThat(s.bean(TestScopeDropRepository.class).ofOwner(new Owner("TASK", task), s.projectId())).singleElement()
                .extracting(Drop::reason).isEqualTo(WHY);
    }
}
