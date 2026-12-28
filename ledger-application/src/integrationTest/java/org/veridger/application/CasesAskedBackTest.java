// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.veridger.testing.Refusals.refusal;

import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.admin.ItemStatusService;
import org.veridger.application.admin.MilestoneService;
import org.veridger.application.support.Expect;
import org.veridger.application.support.Fields;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.Scenario;
import org.veridger.application.support.TestRuns;
import org.veridger.application.write.BatchOpInput;
import org.veridger.application.write.BatchService;
import org.veridger.application.write.ConsoleRetractionService;
import org.veridger.application.write.CorrectCommand;
import org.veridger.application.write.ReviewService;
import org.veridger.application.write.SaveCommand;
import org.veridger.application.write.SaveService;
import org.veridger.application.write.TransitionCommand;
import org.veridger.application.write.TransitionService;
import org.veridger.application.write.WriteResult.TransitionResult;
import org.veridger.database.repository.MilestoneRepository;
import org.veridger.database.repository.TestCaseDemandRepository;
import org.veridger.database.repository.TestScopeRepository.Owner;
import org.veridger.domain.error.TransitionCode;
import org.veridger.domain.error.TransitionException;
import org.veridger.domain.error.TrustCode;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.testing.TestOwners;

/**
 * A reviewer who returns work can name the test cases that it lost and must have again. Until they are back and met the work is not
 * complete, and only a reviewer or the owner can take the request back.
 */
@VeridgerKind("INT")
@LedgerServiceTest
class CasesAskedBackTest {

    private static final String MILESTONE = "18.2.0";
    private static final String NOT_NEEDED = "the feature of this case was removed";

    /** A task whose scope lost the cases b::one and b::two before they were met, and that its author reported as finished. */
    private static String reportedWithoutTwo(Scenario s, String gate) {
        TestRuns.enable(s, MILESTONE);
        TestRuns.attribute(s, "test_gate", gate);
        TestRuns.sync(s, MILESTONE, "b::kept", "b::one", "b::two");
        String task = s.bean(SaveService.class).save(Scenario.AUTHOR, new SaveCommand(Scenario.uuid(), "task", null, 0L,
                Fields.of(s.taskFields("work that lost cases")), Scenario.REASON, MILESTONE)).id();
        batch(s, TestRuns.rule(s, "task", task, null, "TAG", "b"),
                TestRuns.rule(s, "task", task, "EXCLUDE", "CASE", one(s)),
                TestRuns.rule(s, "task", task, "EXCLUDE", "CASE", two(s)));
        TestRuns.publish(s, MILESTONE, "PASS", "b::kept");
        complete(s, task);
        s.ctx().clock().set(s.ctx().clock().instant().plusSeconds(60));
        return task;
    }

    private static String one(Scenario s) {
        return TestRuns.caseId(s, "b::one");
    }

    private static String two(Scenario s) {
        return TestRuns.caseId(s, "b::two");
    }

    private static void batch(Scenario s, BatchOpInput... ops) {
        s.bean(BatchService.class).batch(Scenario.AUTHOR, Scenario.uuid(), List.of(ops));
    }

    /** Takes the rule with this number out of the scope of the task again. */
    private static void removeRule(Scenario s, String task, int selectorNo) {
        batch(s, new BatchOpInput.TestLink(s.projectId(), "task", task, "remove", null, null, null, null, null, null, selectorNo,
                Scenario.REASON));
    }

    private static TransitionResult complete(Scenario s, String task) {
        return s.bean(TransitionService.class).transition(Scenario.AUTHOR, s.withEvidence(Scenario.AUTHOR,
                s.move("task", task, s.task(task).version(), "COMPLETED", Scenario.EVIDENCE)));
    }

    private static TransitionResult review(Scenario s, String entity, String id, long version, String to,
            @Nullable List<@Nullable String> asked) {
        return s.bean(ReviewService.class).review(Scenario.REVIEWER, new TransitionCommand(Scenario.uuid(), entity, id, version, to,
                Scenario.REASON, Scenario.EVIDENCE, null, null, s.archivedAttachment(Scenario.REVIEWER), null, null, null, asked,
                null));
    }

    private static TransitionResult returned(Scenario s, String task, String... asked) {
        TransitionResult returned = review(s, "task", task, s.task(task).version(), "ACTIVE", List.of(asked));
        // only results that are published after the return count
        s.ctx().clock().set(s.ctx().clock().instant().plusSeconds(60));
        return returned;
    }

    private static List<String> asked(Scenario s, String task) {
        return s.bean(TestCaseDemandRepository.class).ofOwner(new Owner("TASK", task)).stream()
                .map(TestCaseDemandRepository.Demand::caseId).toList();
    }

    private static void refusedFor(Scenario s, String task, String... missing) {
        assertThatThrownBy(() -> complete(s, task)).isInstanceOfSatisfying(TransitionException.class, e -> {
            assertThat(e.code()).isEqualTo(TransitionCode.CASES_NOT_RETURNED);
            assertThat(e.details()).containsEntry("cases", List.of(missing));
        });
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10355")
    @ParameterizedTest
    @ValueSource(strings = {"Y", "N"})
    @DisplayName("a reviewer who returns work asks dropped cases back: with the test gate on or off the work cannot be completed until its scope has them again and they are met; a case that was not dropped, a move that is no return, and a specification are refused")
    void theWorkIsCompleteWhenTheCasesAreBackAndMet(String gate, Scenario s) {
        String task = reportedWithoutTwo(s, gate);
        long version = s.task(task).version();
        String kept = TestRuns.caseId(s, "b::kept");

        assertThatThrownBy(() -> review(s, "task", task, version, "ACTIVE", List.of(one(s), kept)))
                .satisfies(refusal("cases_to_return[1]", ValidationReason.CASE_NOT_DROPPED, kept));
        assertThatThrownBy(() -> review(s, "task", task, version, "VERIFIED", List.of(one(s))))
                .satisfies(refusal("cases_to_return", ValidationReason.ONLY_WITH_A_RETURN));
        String spec = s.newSpec("a specification has no scope").id();
        s.bean(TransitionService.class).transition(Scenario.AUTHOR, s.withEvidence(Scenario.AUTHOR,
                s.move("spec", spec, 1, "COMPLETED", Scenario.EVIDENCE)));
        assertThatThrownBy(() -> review(s, "spec", spec, 2, "ACTIVE", List.of(one(s))))
                .satisfies(refusal("cases_to_return", ValidationReason.EXISTS_ONLY_FOR, "issue, task"));

        returned(s, task, one(s), two(s));
        assertThat(asked(s, task)).containsExactly(one(s), two(s));
        TestRuns.publish(s, MILESTONE, "PASS", "b::kept");
        refusedFor(s, task, one(s), two(s));

        // back in the scope is not enough: each must be met there
        removeRule(s, task, 2);
        TestRuns.publish(s, MILESTONE, "PASS", "b::one");
        refusedFor(s, task, two(s));
        removeRule(s, task, 3);
        TestRuns.publish(s, MILESTONE, "FAIL", "b::two");
        refusedFor(s, task, two(s));
        TestRuns.publish(s, MILESTONE, "PASS", "b::two");

        // a case that is taken out again is missing again
        batch(s, TestRuns.rule(s, "task", task, "EXCLUDE", "CASE", one(s)));
        refusedFor(s, task, one(s));
        removeRule(s, task, 2);
        assertThat(complete(s, task).to()).isEqualTo("COMPLETED");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10471")
    @ParameterizedTest
    @ValueSource(strings = {"Y", "N"})
    @DisplayName("a case asked back is met only in the milestone of the work: once the work left the milestone that its links read, "
            + "the results there do not bring the case back, with the test gate on or off")
    void aCaseAskedBackIsNotMetInAMilestoneTheWorkLeft(String gate, Scenario s) {
        String task = reportedWithoutTwo(s, gate);
        returned(s, task, one(s));
        removeRule(s, task, 2);
        TestRuns.publish(s, MILESTONE, "PASS", "b::kept", "b::one");
        String next = "18.3.0";
        s.ensureMilestone(next);
        MilestoneService milestones = s.bean(MilestoneService.class);
        milestones.changeItemLink(s.projectId(), s.bean(MilestoneRepository.class).find(s.projectId(), next).orElseThrow().id(),
                HistoryEntity.TASK, task, true);
        milestones.changeItemLink(s.projectId(), s.bean(MilestoneRepository.class).find(s.projectId(), MILESTONE).orElseThrow().id(),
                HistoryEntity.TASK, task, false);

        refusedFor(s, task, one(s));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10356")
    @Test
    @DisplayName("the request for a case is taken back by a reviewer for one case or for all of a return, by the owner, or with the return that is undone; the session that did the work and an author cannot take it back, and a task that owes a case does not move to another project")
    void onlyAReviewerOrTheOwnerTakesTheRequestBack(Scenario s) {
        String task = reportedWithoutTwo(s, "N");
        long back = returned(s, task, one(s), two(s)).historyId();

        // the session that did the work gets no way around it, whatever it may do in the project
        s.grant(Scenario.AUTHOR, s.projectId(), "verify");
        Expect.fails(() -> correct(s, Scenario.AUTHOR, back, null), TransitionCode.SAME_SESSION);
        Expect.fails(() -> batch(s, new BatchOpInput.Correct(back, Scenario.REASON, null)), TrustCode.VERIFY_NEEDS_REVIEWER_LOGIN);
        assertThatThrownBy(() -> correct(s, Scenario.REVIEWER, back, List.of(TestRuns.caseId(s, "b::kept"))))
                .satisfies(refusal("cases[0]", ValidationReason.CASE_NOT_ASKED_BACK, TestRuns.caseId(s, "b::kept")));
        assertThat(asked(s, task)).containsExactly(one(s), two(s));

        correct(s, Scenario.REVIEWER, back, List.of(one(s)));
        assertThat(asked(s, task)).containsExactly(two(s));
        s.bean(ConsoleRetractionService.class).withdrawCase(TestOwners.OWNER, Scenario.uuid(), back, two(s), NOT_NEEDED);
        assertThat(asked(s, task)).isEmpty();
        complete(s, task);

        // all of a return at once, and a return that is undone
        correct(s, Scenario.REVIEWER, returned(s, task, one(s), two(s)).historyId(), null);
        assertThat(asked(s, task)).isEmpty();
        complete(s, task);
        returned(s, task, one(s));
        assertThat(review(s, "task", task, s.task(task).version(), "COMPLETED", null).reviewReversal()).isTrue();
        assertThat(asked(s, task)).isEmpty();

        // once the work went on after the return, the owner goes past the request for a reason, as past unmet cases
        returned(s, task, one(s));
        s.bean(TransitionService.class).transition(Scenario.AUTHOR, s.move("task", task, s.task(task).version(), "BLOCKED", null));
        Expect.fails(() -> completeAsOwner(s, task, null), TransitionCode.CASES_NOT_RETURNED);
        completeAsOwner(s, task, NOT_NEEDED);
        assertThat(s.task(task).state().name()).isEqualTo("COMPLETED");

        workThatOwesACaseStays(s);
    }

    private static void workThatOwesACaseStays(Scenario s) {
        String task = "FREE-TEXT-TASK";
        s.bean(SaveService.class).save(Scenario.AUTHOR, new SaveCommand(Scenario.uuid(), "task", task, 0L,
                Fields.of(s.taskFields("work that lost a case")), Scenario.REASON, MILESTONE));
        batch(s, TestRuns.rule(s, "task", task, null, "CASE", one(s)), TestRuns.rule(s, "task", task, "EXCLUDE", "CASE", one(s)));
        complete(s, task);
        returned(s, task, one(s));
        String other = s.otherProject();
        s.grant(Scenario.AUTHOR, other, "task_create", "task_update");

        assertThatThrownBy(() -> s.bean(SaveService.class).save(Scenario.AUTHOR, s.edit("task", task, s.task(task).version(),
                Map.of("project_id", other)))).satisfies(refusal("project_id", ValidationReason.CASES_ASKED_BACK, one(s)));
    }

    private static void completeAsOwner(Scenario s, String task, @Nullable String reason) {
        s.bean(ItemStatusService.class).change(TestOwners.OWNER, Scenario.uuid(), "task", task, s.task(task).version(),
                "COMPLETED", Scenario.REASON, null, reason);
    }

    private static void correct(Scenario s, String reviewer, long historyId, @Nullable List<@Nullable String> cases) {
        s.bean(ReviewService.class).reviewCorrect(reviewer, new CorrectCommand(Scenario.uuid(), historyId, NOT_NEEDED, null, cases));
    }
}
