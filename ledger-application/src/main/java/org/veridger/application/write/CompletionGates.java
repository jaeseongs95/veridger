// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import org.veridger.application.history.ChangeSet;
import org.veridger.application.tests.RecordTexts;
import org.veridger.database.repository.MilestoneRepository;
import org.veridger.database.repository.TestItemRepository;
import org.veridger.database.repository.TestMilestonePin;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.IssueStatus;
import org.veridger.domain.rule.LifecycleState;
import org.veridger.domain.rule.SpecStatus;
import org.veridger.domain.rule.TaskState;
import org.veridger.domain.value.ProjectId;

/**
 * The gates that a completion passes, asked in one order on both ways to complete a record (a transition and a deliverable
 * recorded with {@code mark_done}): the verification record, the test scope, the work rules, the items that a reviewer asked
 * back and the coverage. The caller holds the row of the record. What a gate let through for a reason is written into the
 * history entry of the completion ({@link Passed#addTo}) and kept as a waiver of it ({@link #recordWaivers}).
 */
@Component
@RequiredArgsConstructor
class CompletionGates {

    private final VerificationGate verificationGate;
    private final TestGate testGate;
    private final WorkRuleCheckGate workRuleCheckGate;
    private final ItemChecks itemChecks;
    private final CoverageGate coverageGate;
    private final CompletionWaivers waivers;
    private final RecordTexts recordTexts;
    private final MilestoneRepository milestones;
    private final TestMilestonePin milestonePin;

    /** A record that is about to move to {@code to}. */
    record Completion(HistoryEntity entity, String id, ProjectId project, LifecycleState to) {
    }

    /**
     * The waiver reasons of a call for each gate, each null when not given.
     *
     * @param tests also the reason that lets the coverage gate through
     * @param items the reason that goes past the items that a reviewer asked back
     */
    record Reasons(@Nullable String verification, @Nullable String tests, @Nullable String rules, @Nullable String items) {

        /** The reasons of a transition: why work has no test case also goes past the items asked back. */
        static Reasons ofTransition(@Nullable String verification, @Nullable String tests, @Nullable String rules) {
            return new Reasons(verification, tests, rules, tests);
        }

        /** A call that can give no other reason than why work without a test case is complete. */
        static Reasons ofTests(@Nullable String tests) {
            return new Reasons(null, tests, null, null);
        }
    }

    /** What the gates let through for a reason; nothing when every gate was met or none asked. */
    record Passed(@Nullable String verification, TestGate.@Nullable Status tests, CoverageGate.@Nullable Waived coverage,
            ItemChecks.@Nullable Waived items, WorkRuleCheckGate.@Nullable WaiverPlan rules) {

        static final Passed NONE = new Passed(null, null, null, null, null);

        /** The changes of the completion with a change for every gate that was waived. */
        ChangeSet addTo(ChangeSet changes, @Nullable String testsReason) {
            ChangeSet out = changes;
            if (verification != null) {
                out = out.with(TransitionOperation.VERIFICATION_WAIVED, null, verification);
            }
            if (tests != null || coverage != null || items != null) {
                out = out.with(TransitionOperation.TESTS_WAIVED, null, testsReason);
            }
            if (rules != null) {
                out = out.with(TransitionOperation.RULES_WAIVED, null, rules.reason());
            }
            return out;
        }

        Passed withRules(WorkRuleCheckGate.@Nullable WaiverPlan plan) {
            return new Passed(verification, tests, coverage, items, plan);
        }
    }

    /**
     * Asks every gate, in this order, and refuses the completion at the first that does not let it through.
     *
     * @param itemText the text that holds the items of a specification or a task; an issue has none
     */
    Passed check(WriteContext ctx, Completion completion, @Nullable String itemText, Reasons reasons) {
        List<TestItemRepository.Change> asked = pin(completion);
        Optional<String> verification = verification(ctx, completion, reasons);
        TestGate.Status tests = tests(ctx, completion, reasons);
        WorkRuleCheckGate.WaiverPlan rules = rules(ctx, completion, reasons.rules());
        LifecycleState to = completion.to();
        ItemChecks.Waived items = null;
        if (completion.entity() != HistoryEntity.ISSUE && (to == SpecStatus.COMPLETED || to == TaskState.COMPLETED)) {
            items = itemChecks.requireReturned(ctx, completion.entity(), completion.id(), completion.project().value(), asked,
                    itemText, reasons.items());
        }
        return new Passed(verification.orElse(null), tests, coverage(ctx, completion, reasons), items, rules);
    }

    /**
     * What holds the completion of the record besides the test gate and that the reason of the owner at the console lets
     * through: the items asked back that its text lacks and the milestones that do not check it, as the gates decide them.
     */
    List<ConsoleTransitionService.Hold> holds(HistoryEntity entity, String id, ProjectId project) {
        List<ConsoleTransitionService.Hold> holds = new ArrayList<>();
        if (entity != HistoryEntity.ISSUE) {
            String text = recordTexts.of(entity, List.of(id)).get(id);
            List<String> missing = itemChecks.notReturned(entity, id, project.value(), text);
            if (!missing.isEmpty()) {
                holds.add(new ConsoleTransitionService.Hold(ConsoleTransitionService.Held.ITEMS, String.join(" | ", missing)));
            }
        }
        List<CoverageGate.Unchecked> unchecked = coverageGate.unchecked(entity, id, project);
        if (!unchecked.isEmpty()) {
            holds.add(new ConsoleTransitionService.Hold(ConsoleTransitionService.Held.COVERAGE,
                    unchecked.stream().map(u -> u.milestone().name()).collect(Collectors.joining(", "))));
        }
        return List.copyOf(holds);
    }

    /**
     * The gates of an issue that its transition asks before it saves the issue. Its work rules it checks afterwards, once the
     * issue is saved and the caller authorized ({@link #rules}).
     */
    Passed checkIssue(WriteContext ctx, Completion completion, Reasons reasons) {
        pin(completion);
        Optional<String> verification = verification(ctx, completion, reasons);
        TestGate.Status tests = tests(ctx, completion, reasons);
        return new Passed(verification.orElse(null), tests, coverage(ctx, completion, reasons), null, null);
    }

    /**
     * Holds what the coverage and the items asked back of a completion read, before the first gate reads a standing: the
     * milestones in the order of their ids, all at once, then the cases of the items of a specification ({@code LockOrder}).
     * The test gate pins the milestone of the scope again, which holds already. The items asked back do not depend on a
     * setting of the project.
     *
     * @return the items asked back; none when the move is no completion or nothing was asked
     */
    private List<TestItemRepository.Change> pin(Completion completion) {
        LifecycleState to = completion.to();
        if (to != IssueStatus.RESOLVED && to != SpecStatus.COMPLETED && to != TaskState.COMPLETED) {
            return List.of();
        }
        HistoryEntity entity = completion.entity();
        String id = completion.id();
        String project = completion.project().value();
        List<TestItemRepository.Change> asked = entity == HistoryEntity.ISSUE ? List.of() : itemChecks.asked(entity, id);
        TreeSet<String> pinned = new TreeSet<>(coverageGate.milestones(entity, id, completion.project()));
        if (!asked.isEmpty()) {
            testGate.itemsMilestone(entity, id, project).ifPresent(pinned::add);
        }
        pinned.forEach(milestone -> milestonePin.pin(project, milestone));
        if (!asked.isEmpty() && entity == HistoryEntity.SPEC) {
            testGate.pinItemCases(id, project,
                    asked.stream().map(TestItemRepository.Change::key).collect(Collectors.toUnmodifiableSet()));
        }
        return asked;
    }

    /** The work rules of a completion: what was not checked and is waived for {@code reason}, or null. */
    WorkRuleCheckGate.@Nullable WaiverPlan rules(WriteContext ctx, Completion completion, @Nullable String reason) {
        return workRuleCheckGate.waiverOf(ctx, completion.entity(), completion.id(), completion.project(), completion.to(),
                reason);
    }

    /** Records the waivers of a completion, which refer to the history row of it. */
    void recordWaivers(WriteContext ctx, long historyId, Completion completion, Passed passed, @Nullable String testsReason) {
        HistoryEntity entity = completion.entity();
        String id = completion.id();
        ProjectId project = completion.project();
        String toState = completion.to().name();
        String verification = passed.verification();
        if (verification != null) {
            verificationGate.recordWaiver(ctx, historyId, entity, id, project, toState, verification);
        }
        TestGate.Status tests = passed.tests();
        CoverageGate.Waived coverage = passed.coverage();
        ItemChecks.Waived items = passed.items();
        // one row holds the counts of the first gate that was waived, and names every milestone that any of them waived
        if (tests != null) {
            waivers.record(ctx, historyId, entity, id, project, toState, Objects.requireNonNull(testsReason),
                    tests.milestoneId(), tests.tally(), waivedMilestones(completion, passed));
        } else if (coverage != null) {
            waivers.record(ctx, historyId, entity, id, project, toState, Objects.requireNonNull(testsReason),
                    coverage.milestoneIds().getFirst(), coverage.tally(), waivedMilestones(completion, passed));
        } else if (items != null) {
            waivers.record(ctx, historyId, entity, id, project, toState, Objects.requireNonNull(testsReason),
                    items.milestoneId(), items.tally(), waivedMilestones(completion, passed));
        }
        WorkRuleCheckGate.WaiverPlan rules = passed.rules();
        if (rules != null) {
            workRuleCheckGate.recordWaiver(ctx, historyId, entity, id, project, toState, rules);
        }
    }

    /**
     * The milestones that the completion waived: those of the coverage gate and the ones of the test scope. A waiver whose scope
     * read no milestone waives those that hold the record now, and none that it joins later.
     */
    private Set<String> waivedMilestones(Completion completion, Passed passed) {
        Set<String> out = new TreeSet<>();
        CoverageGate.Waived coverage = passed.coverage();
        if (coverage != null) {
            out.addAll(coverage.milestoneIds());
        }
        TestGate.Status tests = passed.tests();
        ItemChecks.Waived items = passed.items();
        // the milestone that each waived scope read; empty for a scope without a link, and for a specification, which has none
        List<Optional<String>> scopes = new ArrayList<>(2);
        if (tests != null) {
            scopes.add(Optional.ofNullable(tests.milestoneId()));
        }
        if (items != null) {
            scopes.add(Optional.ofNullable(items.milestoneId()));
        }
        scopes.forEach(scope -> scope.ifPresent(out::add));
        if (scopes.stream().anyMatch(Optional::isEmpty)) {
            milestones.milestonesForItem(completion.project().value(), completion.entity(), completion.id())
                    .forEach(m -> out.add(m.id()));
        }
        return out;
    }

    private Optional<String> verification(WriteContext ctx, Completion completion, Reasons reasons) {
        return verificationGate.requireForCompletion(ctx, completion.entity(), completion.id(), completion.project(),
                completion.to(), reasons.verification());
    }

    private TestGate.@Nullable Status tests(WriteContext ctx, Completion completion, Reasons reasons) {
        return testGate.waiverOf(ctx, completion.entity(), completion.id(), completion.project(), completion.to(),
                reasons.tests());
    }

    private CoverageGate.@Nullable Waived coverage(WriteContext ctx, Completion completion, Reasons reasons) {
        LifecycleState to = completion.to();
        return to == IssueStatus.RESOLVED || to == SpecStatus.COMPLETED || to == TaskState.COMPLETED
                ? coverageGate.waiverOf(ctx, completion.entity(), completion.id(), completion.project(), reasons.tests()) : null;
    }
}
