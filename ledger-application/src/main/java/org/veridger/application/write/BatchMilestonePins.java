// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import org.veridger.application.gate.Target;
import org.veridger.database.repository.MilestoneRepository;
import org.veridger.database.repository.TestCaseRepository;
import org.veridger.database.repository.TestMilestonePin;
import org.veridger.database.repository.TestScopeRepository;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.CompletionStates;
import org.veridger.domain.rule.LinkKind;
import org.veridger.domain.rule.Scope;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.Tokens;
import org.veridger.domain.value.VisibleText;

/**
 * Finds the milestones that the operations of a batch read or change and pins their summaries in one order, after the records and
 * the grants of the batch are locked ({@link BatchLockPlanner}).
 */
@Component
@RequiredArgsConstructor
class BatchMilestonePins {

    /** The records that own a test scope. */
    private static final HistoryEntity[] SCOPE_OWNERS = {HistoryEntity.ISSUE, HistoryEntity.TASK};
    /** The records whose completion reads every milestone that holds them ({@link CoverageGate#milestones}). */
    private static final HistoryEntity[] COMPLETED_IN_MILESTONES =
            {HistoryEntity.ISSUE, HistoryEntity.SPEC, HistoryEntity.TASK};

    private final TestCaseRepository testCases;
    private final TestScopeRepository testScopes;
    private final MilestoneRepository milestoneRows;
    private final TestMilestonePin milestonePin;

    private record MilestonePinKey(String projectId, String milestoneId) implements Comparable<MilestonePinKey> {
        @Override
        public int compareTo(MilestonePinKey other) {
            int byProject = projectId.compareTo(other.projectId);
            return byProject != 0 ? byProject : milestoneId.compareTo(other.milestoneId);
        }
    }

    /**
     * Pins the milestones of the operations the author is granted. An operation without its grants contributes nothing: it
     * is refused when it runs, and until then the batch neither locks nor looks up a milestone for it, so its refusal says
     * nothing about whether the milestone exists. A milestone of a project other than those the operation is granted in is
     * left out for the same reason.
     */
    void pin(List<BatchOpInput> ops, List<Set<Target>> targetsByOp, Set<Target> authorized) {
        TreeSet<MilestonePinKey> keys = new TreeSet<>();
        boolean readsItemMilestones = ops.stream().anyMatch(BatchMilestonePins::readsItemMilestones);
        for (int i = 0; i < ops.size(); i++) {
            BatchOpInput op = ops.get(i);
            Set<String> granted = grantedProjects(op, targetsByOp.get(i), authorized);
            if (!granted.isEmpty()) {
                TreeSet<MilestonePinKey> named = new TreeSet<>();
                addMilestones(op, readsItemMilestones, granted, named);
                named.stream().filter(key -> granted.contains(key.projectId())).forEach(keys::add);
            }
        }
        // a milestone that does not exist ends the batch as not found before any op writes (a milestone that an op of this
        // batch creates is named by no pin key: its id is allocated by that op, which inserts its own summary row)
        for (MilestonePinKey key : keys) {
            milestonePin.pin(key.projectId(), key.milestoneId());
        }
    }

    /**
     * The projects in which the author holds the grants of {@code op}: those of all its targets, or none when one target is
     * not granted. A deliverable needs only one of its two permissions for deliverables, which its operation picks, and the
     * one that completes its target when it does.
     */
    private static Set<String> grantedProjects(BatchOpInput op, Set<Target> targets, Set<Target> authorized) {
        boolean granted = authorized.containsAll(targets) || op instanceof BatchOpInput.RecordDeliverable
                && targets.stream().filter(target -> isDeliverable(target.scope())).anyMatch(authorized::contains)
                && targets.stream().filter(target -> !isDeliverable(target.scope())).allMatch(authorized::contains);
        if (!granted) {
            return Set.of();
        }
        return targets.stream().filter(authorized::contains).map(target -> target.project().value())
                .collect(Collectors.toUnmodifiableSet());
    }

    private static boolean isDeliverable(Scope scope) {
        return scope == Scope.DELIVERABLE_ADD || scope == Scope.DELIVERABLE_EDIT;
    }

    /**
     * Whether {@code op} reads the milestones that a record is linked to when it runs: a test scope that takes its milestone from
     * those of its issue or task, and a completion, whose gates pin every milestone that holds the record. A record that an
     * earlier operation of the batch creates in a milestone holds that milestone only once the batch runs.
     */
    private static boolean readsItemMilestones(BatchOpInput op) {
        return switch (op) {
            case BatchOpInput.TestLink s -> given(s.milestoneId()).isEmpty() && given(s.milestone()).isEmpty();
            case BatchOpInput.Transition t -> completes(t.to());
            case BatchOpInput.RecordDeliverable d -> Boolean.TRUE.equals(d.markDone());
            case BatchOpInput.Save _, BatchOpInput.RecordCase _, BatchOpInput.Link _, BatchOpInput.Correct _,
                    BatchOpInput.Milestone _, BatchOpInput.RecordVerification _, BatchOpInput.TestTag _,
                    BatchOpInput.Purpose _, BatchOpInput.TestCaseSave _ -> false;
        };
    }

    /**
     * The id or the name that an operation gives, as the operation reads it: in Unicode NFC, without its invisible edges. A blank
     * one is none, and so is one with a character that it may not hold: the operation refuses it with its position in the batch, and
     * nothing is looked up for it before.
     */
    static Optional<String> given(@Nullable String raw) {
        return Optional.of(raw == null ? "" : VisibleText.token(VisibleText.normalize(raw, false)))
                .filter(text -> !text.isEmpty() && VisibleText.firstDisallowed(text, false) < 0);
    }

    /** Adds the milestones that {@code op} reads; {@code granted} are the projects of its targets. */
    private void addMilestones(BatchOpInput op, boolean readsItemMilestones, Set<String> granted,
            TreeSet<MilestonePinKey> keys) {
        switch (op) {
            case BatchOpInput.Transition t -> {
                addScopeMilestone(granted, t.entity(), t.id(), keys);
                if (completes(t.to())) {
                    addHoldingMilestones(granted, t.entity(), t.id(), keys);
                }
            }
            case BatchOpInput.RecordDeliverable d -> {
                if (Boolean.TRUE.equals(d.markDone())) {
                    addScopeMilestone(granted, d.targetEntity(), d.targetId(), keys);
                    addHoldingMilestones(granted, d.targetEntity(), d.targetId(), keys);
                }
            }
            case BatchOpInput.Link l -> {
                if (l.kind() != null && LinkKind.ofToken(l.kind()) == LinkKind.TEST_CASE_MILESTONE) {
                    given(l.b()).ifPresent(milestone -> given(l.a()).flatMap(testCases::findCase)
                            .ifPresent(c -> keys.add(new MilestonePinKey(c.projectId(), milestone))));
                }
            }
            case BatchOpInput.TestCaseSave tc -> BatchLockPlanner.projectId(tc.projectId()).ifPresent(p -> {
                Optional<String> edited = given(tc.id());
                if (edited.isPresent()) {
                    testCases.caseMilestones(p.value(), edited.orElseThrow())
                            .forEach(m -> keys.add(new MilestonePinKey(p.value(), m.milestoneId())));
                } else {
                    if (tc.milestoneIds() != null) {
                        tc.milestoneIds().stream().flatMap(id -> given(id).stream())
                                .forEach(m -> keys.add(new MilestonePinKey(p.value(), m)));
                    }
                    if (tc.milestones() != null) {
                        tc.milestones().stream().filter(Objects::nonNull)
                                .forEach(name -> addNamedMilestone(p, null, name, keys));
                    }
                }
            });
            case BatchOpInput.TestLink s -> BatchLockPlanner.projectId(s.projectId()).ifPresent(p -> {
                // a change holds the milestone that the scope reads now, and a move the one it names as well
                addScopeMilestone(Set.of(p.value()), s.entity(), s.id(), keys);
                if (readsItemMilestones(s)) {
                    addItemMilestones(SCOPE_OWNERS, p, s.entity(), s.id(), keys);
                } else {
                    addNamedMilestone(p, s.milestoneId(), s.milestone(), keys);
                }
            });
            // A milestone whose items an op links or unlinks: a later op of the batch (a test scope without a milestone, a
            // completion) reads the milestones of those items, which this op changes before it runs. A milestone that an op
            // renames: a later op may name it by its new name, which no lookup before the batch can find.
            case BatchOpInput.Milestone m -> BatchLockPlanner.projectId(m.projectId()).ifPresent(p -> {
                boolean renames = m.milestoneId() != null && m.name() != null;
                if (!Boolean.TRUE.equals(m.create())
                        && (renames || hasItems(m.linkItems()) || hasItems(m.unlinkItems()))) {
                    addNamedMilestone(p, m.milestoneId(), m.name(), keys);
                }
            });
            // a record created in a milestone, when a test scope or a completion of the batch may read the milestone from it; a
            // milestone that does not exist is left to the save, which refuses it with its position in the batch
            case BatchOpInput.Save s -> {
                if (readsItemMilestones && Tokens.find(s.entity(), COMPLETED_IN_MILESTONES).isPresent()) {
                    BatchLockPlanner.mentionedProject(s.fields()).ifPresent(p -> {
                        Optional<String> milestoneId = given(s.milestoneId());
                        if (milestoneId.isPresent()) {
                            milestoneRows.findById(p.value(), milestoneId.orElseThrow())
                                    .ifPresent(ms -> keys.add(new MilestonePinKey(p.value(), ms.id())));
                        } else {
                            addNamedMilestone(p, null, s.milestone(), keys);
                        }
                    });
                }
            }
            case BatchOpInput.RecordCase _, BatchOpInput.Correct _, BatchOpInput.RecordVerification _,
                    BatchOpInput.TestTag _, BatchOpInput.Purpose _ -> {
            }
        }
    }

    /** Adds the milestone that an operation names by its id or, without one, by its name; an unknown name adds none. */
    private void addNamedMilestone(ProjectId project, @Nullable String id, @Nullable String name,
            TreeSet<MilestonePinKey> keys) {
        given(id).ifPresentOrElse(milestoneId -> keys.add(new MilestonePinKey(project.value(), milestoneId)),
                () -> given(name).flatMap(text -> milestoneRows.find(project.value(), text))
                        .ifPresent(ms -> keys.add(new MilestonePinKey(project.value(), ms.id()))));
    }

    private static boolean hasItems(BatchOpInput.@Nullable MilestoneItems items) {
        return items != null && (notEmpty(items.issue()) || notEmpty(items.spec()) || notEmpty(items.task()));
    }

    private static boolean notEmpty(@Nullable List<@Nullable String> ids) {
        return ids != null && !ids.isEmpty();
    }

    /** Whether a move to {@code to} is a completion, which the gates decide on the milestones that hold the record. */
    private static boolean completes(@Nullable String to) {
        String target = given(to).orElse("");
        return CompletionStates.COMPLETIONS.stream().anyMatch(target::equalsIgnoreCase);
    }

    /** Adds every milestone that holds the record in one of the projects, as its completion pins them. */
    private void addHoldingMilestones(Set<String> projects, @Nullable String rawEntity, @Nullable String rawId,
            TreeSet<MilestonePinKey> keys) {
        projects.stream().sorted().forEach(project ->
                addItemMilestones(COMPLETED_IN_MILESTONES, ProjectId.of(project), rawEntity, rawId, keys));
    }

    private void addItemMilestones(HistoryEntity[] holders, ProjectId project, @Nullable String rawEntity,
            @Nullable String rawId, TreeSet<MilestonePinKey> keys) {
        Optional<HistoryEntity> entity = Tokens.find(rawEntity, holders);
        Optional<String> id = given(rawId);
        if (entity.isEmpty() || id.isEmpty()) {
            return;
        }
        milestoneRows.milestonesForItem(project.value(), entity.orElseThrow(), id.orElseThrow())
                .forEach(ms -> keys.add(new MilestonePinKey(project.value(), ms.id())));
    }

    /** Adds the milestone that the links of an issue or a task read in one of the projects. */
    private void addScopeMilestone(Set<String> projects, @Nullable String rawEntity, @Nullable String rawId,
            TreeSet<MilestonePinKey> keys) {
        Optional<HistoryEntity> entity = Tokens.find(rawEntity, SCOPE_OWNERS);
        Optional<String> id = given(rawId);
        if (entity.isEmpty() || id.isEmpty()) {
            return;
        }
        // only the links of an issue or a task read a milestone
        TestScopeRepository.Owner owner = new TestScopeRepository.Owner(entity.orElseThrow().name(), id.orElseThrow());
        projects.stream().sorted().forEach(project -> testScopes.links(project, owner).stream().findFirst()
                .filter(l -> l.milestoneId() != null)
                .ifPresent(l -> keys.add(new MilestonePinKey(l.projectId(), Objects.requireNonNull(l.milestoneId())))));
    }
}
