// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.veridger.application.admin.MilestoneService.ItemRef;
import org.veridger.application.gate.Target;
import org.veridger.application.gate.WriteGate;
import org.veridger.database.repository.CommonCodeRepository;
import org.veridger.database.repository.EntityLookupRepository;
import org.veridger.database.repository.MilestoneRepository;
import org.veridger.database.repository.ProjectRepository;
import org.veridger.database.repository.TestCaseRepository;
import org.veridger.database.repository.TestMilestonePin;
import org.veridger.database.repository.TestScopeRepository;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.ConflictException;
import org.veridger.domain.model.CodeCatalog;
import org.veridger.domain.model.Criterion;
import org.veridger.domain.model.Project;
import org.veridger.domain.rule.CodeDirection;
import org.veridger.domain.rule.CodeGroup;
import org.veridger.domain.rule.DeliverableTarget;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.IssueStatus;
import org.veridger.domain.rule.LinkKind;
import org.veridger.domain.rule.LockOrder;
import org.veridger.domain.rule.Scope;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.CodeValue;
import org.veridger.domain.value.CriterionId;
import org.veridger.domain.value.IssueId;
import org.veridger.domain.value.ProjectCode;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.SpecId;
import org.veridger.domain.value.TaskId;
import org.veridger.domain.value.Tokens;
import org.springframework.stereotype.Component;

/**
 * Plans and acquires all entity, {@code session_grant}, and milestone-summary locks for a multi-operation
 * {@link BatchService#batch} transaction in the exact global canonical lock order ({@link LockOrder}):
 * {@code project (id asc) -> issue -> spec -> task -> milestone_criterion -> session_grant -> common_code ->
 * test_ms_summary (Tier 9, milestone_id asc)}.
 */
@Component
class BatchLockPlanner {

    private static final HistoryEntity[] STATEFUL = {
        HistoryEntity.ISSUE, HistoryEntity.SPEC, HistoryEntity.TASK, HistoryEntity.CRITERION
    };

    /** The kinds a verification record can be about. */
    static final HistoryEntity[] VERIFICATION_TARGETS = {HistoryEntity.ISSUE, HistoryEntity.SPEC, HistoryEntity.TASK};

    /** The records that own a test scope. */
    private static final HistoryEntity[] SCOPE_OWNERS = {HistoryEntity.ISSUE, HistoryEntity.TASK};

    private final Rows rows;
    private final ProjectRepository projects;
    private final CorrectOperation correctOperation;
    private final WriteGate gate;
    private final CommonCodeRepository codes;
    private final EntityLookupRepository lookup;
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

    BatchLockPlanner(Rows rows, ProjectRepository projects, CorrectOperation correctOperation, WriteGate gate,
            CommonCodeRepository codes, EntityLookupRepository lookup, TestCaseRepository testCases,
            TestScopeRepository testScopes, MilestoneRepository milestoneRows, TestMilestonePin milestonePin) {
        this.rows = rows;
        this.projects = projects;
        this.correctOperation = correctOperation;
        this.gate = gate;
        this.codes = codes;
        this.lookup = lookup;
        this.testCases = testCases;
        this.testScopes = testScopes;
        this.milestoneRows = milestoneRows;
        this.milestonePin = milestonePin;
    }

    /**
     * Acquires entity pins (Tiers 1..5) and available {@code session_grant} locks (Tier 6) in strict canonical order
     * before any operation in {@code ops} executes.
     */
    BatchBuffer acquireLocks(AuthorId author, List<BatchOpInput> ops) {
        TreeSet<ProjectId> projectIds = new TreeSet<>(LockOrder.PROJECT);
        TreeSet<IssueId> issueIds = new TreeSet<>(Comparator.comparing(IssueId::value));
        TreeSet<SpecId> specIds = new TreeSet<>(Comparator.comparing(SpecId::value));
        Map<SpecId, ProjectId> hierarchySpecs = new LinkedHashMap<>();
        TreeSet<TaskId> taskIds = new TreeSet<>(Comparator.comparing(TaskId::value));
        TreeSet<CriterionId> criterionIds = new TreeSet<>(Comparator.comparing(CriterionId::value));
        Map<CriterionId, Optional<ProjectId>> discoveredCriteria = new HashMap<>();

        // Phase 0: read-only discovery of all existing entities & projects touched by the batch
        for (BatchOpInput op : ops) {
            discoverEntities(op, projectIds, issueIds, specIds, hierarchySpecs, taskIds, criterionIds,
                    discoveredCriteria);
        }

        // Phase 1: acquire all entity locks in strict global order (Tiers 1..5)
        for (ProjectId p : projectIds) {
            rows.pinProject(p);
        }
        Map<String, ProjectId> issueProjects = new HashMap<>();
        for (IssueId i : issueIds) {
            if (rows.pinIssue(i)) {
                rows.findIssue(i).ifPresent(row -> issueProjects.put(row.id().value(), row.projectId()));
            }
        }
        Map<String, ProjectId> specProjects = new HashMap<>();
        // A specification that another transaction moved meanwhile stays unpinned: nobody is authorized yet, so the refusal is
        // left to its operation, which answers a caller without a grant there as it does for an id that no record has.
        List<SpecId> movedAway = new ArrayList<>();
        for (SpecId s : specIds) {
            ProjectId expected = hierarchySpecs.get(s);
            if (expected != null) {
                if (rows.pinSpecInProject(s, expected)) {
                    specProjects.put(s.value(), expected);
                } else {
                    ProjectId moved = rows.spec(s).projectId();
                    if (projectIds.contains(moved) && rows.pinSpecInProject(s, moved)) {
                        specProjects.put(s.value(), moved);
                    } else {
                        movedAway.add(s);
                    }
                }
            } else {
                specProjects.put(s.value(), rows.pinSpec(s));
            }
        }
        movedAway.forEach(specIds::remove);
        Map<String, ProjectId> taskProjects = new HashMap<>();
        for (TaskId t : taskIds) {
            taskProjects.put(t.value(), rows.pinTask(t));
        }
        Map<String, ProjectId> criterionProjects = new HashMap<>();
        for (CriterionId c : criterionIds) {
            criterionProjects.put(c.value(), rows.pinCriterion(c));
        }

        // Phase 1.5: collect all (project, scope) targets after Phase 1 pins and lock live grants once in canonical order
        List<Set<Target>> targetsByOp = collectGrantTargets(ops, issueProjects, specProjects, taskProjects,
                criterionProjects);
        Set<Target> candidates = new LinkedHashSet<>();
        targetsByOp.forEach(candidates::addAll);
        Set<Target> authorized = gate.authorizeAvailable(author, candidates);

        // Phase 1.6: the codes of the relation kinds that the batch writes, in the order of their characters
        Map<String, CodeDirection> heldKinds = holdRelationKinds(ops);

        // Phase 1.7 (Tier 9): pre-lock test_ms_summary rows in canonical ascending (project_id, milestone_id) order
        pinMilestones(ops, targetsByOp, authorized);

        return new BatchBuffer(projectIds, issueIds, specIds, taskIds, criterionIds, authorized, heldKinds);
    }

    /**
     * Pins the milestones of the operations the author is granted. An operation without its grants contributes nothing: it
     * is refused when it runs, and until then the batch neither locks nor looks up a milestone for it, so its refusal says
     * nothing about whether the milestone exists. A milestone of a project other than those the operation is granted in is
     * left out for the same reason.
     */
    private void pinMilestones(List<BatchOpInput> ops, List<Set<Target>> targetsByOp, Set<Target> authorized) {
        TreeSet<MilestonePinKey> keys = new TreeSet<>();
        boolean readsItemMilestones = ops.stream().anyMatch(BatchLockPlanner::readsItemMilestones);
        for (int i = 0; i < ops.size(); i++) {
            BatchOpInput op = ops.get(i);
            Set<String> granted = grantedProjects(op, targetsByOp.get(i), authorized);
            if (!granted.isEmpty()) {
                TreeSet<MilestonePinKey> named = new TreeSet<>();
                addMilestones(op, readsItemMilestones, named);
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

    /** Whether {@code op} is a test scope that takes its milestone from the milestones its issue or task is linked to. */
    private static boolean readsItemMilestones(BatchOpInput op) {
        return op instanceof BatchOpInput.TestScope s && (s.milestoneId() == null || s.milestoneId().isBlank())
                && (s.milestone() == null || s.milestone().isBlank());
    }

    private void addMilestones(BatchOpInput op, boolean readsItemMilestones, TreeSet<MilestonePinKey> keys) {
        switch (op) {
            case BatchOpInput.Transition t -> addScopeMilestone(t.entity(), t.id(), keys);
            case BatchOpInput.RecordDeliverable d -> {
                if (Boolean.TRUE.equals(d.markDone())) {
                    addScopeMilestone(d.targetEntity(), d.targetId(), keys);
                }
            }
            case BatchOpInput.Link l -> {
                if (l.kind() != null && LinkKind.ofToken(l.kind()) == LinkKind.TEST_CASE_MILESTONE
                        && l.a() != null && !l.a().isBlank() && l.b() != null && !l.b().isBlank()) {
                    testCases.findCase(l.a().strip()).ifPresent(c -> keys.add(
                            new MilestonePinKey(c.projectId(), l.b().strip())));
                }
            }
            case BatchOpInput.TestCaseSave tc -> projectId(tc.projectId()).ifPresent(p -> {
                if (tc.id() != null && !tc.id().isBlank()) {
                    testCases.caseMilestones(p.value(), tc.id().strip())
                            .forEach(m -> keys.add(new MilestonePinKey(p.value(), m.milestoneId())));
                } else {
                    if (tc.milestoneIds() != null) {
                        tc.milestoneIds().stream().filter(Objects::nonNull).map(String::strip)
                                .filter(s -> !s.isEmpty())
                                .forEach(m -> keys.add(new MilestonePinKey(p.value(), m)));
                    }
                    if (tc.milestones() != null) {
                        tc.milestones().stream().filter(Objects::nonNull)
                                .forEach(name -> addNamedMilestone(p, null, name, keys));
                    }
                }
            });
            case BatchOpInput.TestScope s -> projectId(s.projectId()).ifPresent(p -> {
                if (readsItemMilestones(s)) {
                    addScopeMilestone(s.entity(), s.id(), keys);
                    addItemMilestones(p, s.entity(), s.id(), keys);
                } else {
                    addNamedMilestone(p, s.milestoneId(), s.milestone(), keys);
                }
            });
            case BatchOpInput.TestWaiver w -> projectId(w.projectId())
                    .ifPresent(p -> addNamedMilestone(p, w.milestoneId(), w.milestone(), keys));
            // A milestone whose items an op links or unlinks: a later op of the batch (a test scope without a milestone, a
            // completion) reads the milestones of those items, which this op changes before it runs. A milestone that an op
            // renames: a later op may name it by its new name, which no lookup before the batch can find.
            case BatchOpInput.Milestone m -> projectId(m.projectId()).ifPresent(p -> {
                boolean renames = m.milestoneId() != null && m.name() != null;
                if (!Boolean.TRUE.equals(m.create())
                        && (renames || hasItems(m.linkItems()) || hasItems(m.unlinkItems()))) {
                    addNamedMilestone(p, m.milestoneId(), m.name(), keys);
                }
            });
            // an issue or a task created in a milestone, when a test scope of the batch may take the milestone from it; a
            // milestone that does not exist is left to the save, which refuses it with its position in the batch
            case BatchOpInput.Save s -> {
                if (readsItemMilestones && Tokens.find(s.entity(), SCOPE_OWNERS).isPresent()) {
                    mentionedProject(s.fields()).ifPresent(p -> {
                        if (s.milestoneId() != null && !s.milestoneId().isBlank()) {
                            milestoneRows.findById(p.value(), s.milestoneId().strip())
                                    .ifPresent(ms -> keys.add(new MilestonePinKey(p.value(), ms.id())));
                        } else {
                            addNamedMilestone(p, null, s.milestone(), keys);
                        }
                    });
                }
            }
            case BatchOpInput.RecordCase _, BatchOpInput.Correct _, BatchOpInput.RecordVerification _,
                    BatchOpInput.TestTag _ -> {
            }
        }
    }

    /** Adds the milestone that an operation names by its id or, without one, by its name; an unknown name adds none. */
    private void addNamedMilestone(ProjectId project, @Nullable String id, @Nullable String name,
            TreeSet<MilestonePinKey> keys) {
        if (id != null && !id.isBlank()) {
            keys.add(new MilestonePinKey(project.value(), id.strip()));
        } else if (name != null && !name.isBlank()) {
            milestoneRows.find(project.value(), name.strip())
                    .ifPresent(ms -> keys.add(new MilestonePinKey(project.value(), ms.id())));
        }
    }

    private static boolean hasItems(BatchOpInput.@Nullable MilestoneItems items) {
        return items != null && (notEmpty(items.issue()) || notEmpty(items.spec()) || notEmpty(items.task()));
    }

    private static boolean notEmpty(@Nullable List<@Nullable String> ids) {
        return ids != null && !ids.isEmpty();
    }

    private void addItemMilestones(ProjectId project, @Nullable String rawEntity, @Nullable String rawId,
            TreeSet<MilestonePinKey> keys) {
        if (rawEntity == null || rawId == null || rawId.isBlank()) {
            return;
        }
        Optional<HistoryEntity> entity = Tokens.find(rawEntity, SCOPE_OWNERS);
        if (entity.isEmpty()) {
            return;
        }
        milestoneRows.milestonesForItem(project.value(), entity.orElseThrow(), rawId.strip())
                .forEach(ms -> keys.add(new MilestonePinKey(project.value(), ms.id())));
    }

    private void addScopeMilestone(@Nullable String rawEntity, @Nullable String rawId, TreeSet<MilestonePinKey> keys) {
        if (rawEntity == null || rawId == null || rawId.isBlank()) {
            return;
        }
        Optional<HistoryEntity> entity = Tokens.find(rawEntity, SCOPE_OWNERS);
        if (entity.isEmpty()) {
            return;
        }
        testScopes.selectors(new TestScopeRepository.Owner(entity.orElseThrow().name(), rawId.strip())).stream()
                .findFirst().ifPresent(s -> keys.add(new MilestonePinKey(s.projectId(), s.milestoneId())));
    }

    /**
     * Holds the code of every relation kind that a link of the batch names (see {@link CommonCodeRepository#holdDirection}),
     * sorted by the characters of the code, so that two batches never hold two codes in two orders. A kind that is not a code
     * of the group is left out: the link refuses it itself.
     */
    private Map<String, CodeDirection> holdRelationKinds(List<BatchOpInput> ops) {
        TreeSet<String> kinds = new TreeSet<>();
        for (BatchOpInput op : ops) {
            if (op instanceof BatchOpInput.Link l && l.kind() != null && CodeValue.FORMAT.matcher(l.kind()).matches()
                    && LinkKind.ofToken(l.kind()) == LinkKind.RELATION) {
                kinds.add(l.kind());
            }
        }
        Map<String, CodeDirection> held = new HashMap<>();
        CodeCatalog catalog = codes.catalog(CodeGroup.RELATION_KIND);
        for (String kind : kinds) {
            Optional<CodeDirection> direction = catalog.directionOf(CodeValue.of(kind));
            if (direction.isPresent()) {
                if (!codes.holdDirection(CodeGroup.RELATION_KIND, CodeValue.of(kind), direction.orElseThrow())) {
                    throw new ConflictException(ConflictCode.CONCURRENT_MODIFICATION, List.of("common_code", kind));
                }
                held.put(kind, direction.orElseThrow());
            }
        }
        return held;
    }

    private void discoverEntities(BatchOpInput op, TreeSet<ProjectId> projectIds, TreeSet<IssueId> issueIds,
            TreeSet<SpecId> specIds, Map<SpecId, ProjectId> hierarchySpecs, TreeSet<TaskId> taskIds,
            TreeSet<CriterionId> criterionIds, Map<CriterionId, Optional<ProjectId>> discoveredCriteria) {
        switch (op) {
            case BatchOpInput.Save s -> discoverSave(s, projectIds, issueIds, specIds, hierarchySpecs, taskIds,
                    criterionIds, discoveredCriteria);
            case BatchOpInput.Transition t -> discoverTransition(t, projectIds, issueIds, specIds, taskIds,
                    criterionIds, discoveredCriteria);
            case BatchOpInput.RecordDeliverable d -> discoverDeliverable(d, issueIds, specIds, taskIds);
            case BatchOpInput.RecordCase c -> addIssueIfPresent(c.issueId(), issueIds);
            case BatchOpInput.Link l -> discoverLink(l, projectIds, issueIds, specIds, taskIds, criterionIds,
                    discoveredCriteria);
            case BatchOpInput.Correct c -> discoverCorrect(c, projectIds, issueIds, specIds, taskIds, criterionIds,
                    discoveredCriteria);
            case BatchOpInput.Milestone m -> projectId(m.projectId()).filter(projects::existsById).ifPresent(project -> {
                projectIds.add(project);
                discoverMilestoneItems(project, m, issueIds, specIds, taskIds);
            });
            case BatchOpInput.RecordVerification v -> discoverVerification(v, projectIds, issueIds, specIds, taskIds);
            // a test scope, waiver, tag, or case save writes under the row of its project
            case BatchOpInput.TestScope t -> projectId(t.projectId()).filter(projects::existsById).ifPresent(projectIds::add);
            case BatchOpInput.TestWaiver w -> projectId(w.projectId()).filter(projects::existsById).ifPresent(projectIds::add);
            case BatchOpInput.TestTag t -> projectId(t.projectId()).filter(projects::existsById).ifPresent(projectIds::add);
            case BatchOpInput.TestCaseSave tc -> {
                projectId(tc.projectId()).filter(projects::existsById).ifPresent(projectIds::add);
                specIds(tc).forEach(id -> addSpecIfPresent(id.strip(), specIds));
            }
        }
    }

    /** The specifications that a new case is linked to, as given. */
    private static List<String> specIds(BatchOpInput.TestCaseSave tc) {
        return tc.specIds() == null ? List.of()
                : tc.specIds().stream().filter(Objects::nonNull).map(Objects::requireNonNull).toList();
    }

    /**
     * A verification record pins its project (its number is taken from the project row) and the rows of its targets, as the
     * single write does ({@link RecordVerificationOperation}); a target that does not exist is left to the operation to refuse.
     */
    private void discoverVerification(BatchOpInput.RecordVerification v, TreeSet<ProjectId> projectIds,
            TreeSet<IssueId> issueIds, TreeSet<SpecId> specIds, TreeSet<TaskId> taskIds) {
        projectId(v.projectId()).filter(projects::existsById).ifPresent(projectIds::add);
        if (v.targets() == null) {
            return;
        }
        for (RecordVerificationCommand.TargetInput target : v.targets()) {
            if (target == null) {
                continue;
            }
            // an unknown kind is left out: the operation refuses it with its position in the batch
            Optional<HistoryEntity> kind = Tokens.find(target.entity(), VERIFICATION_TARGETS);
            kind.filter(HistoryEntity.ISSUE::equals).ifPresent(_ -> addIssueIfPresent(target.id(), issueIds));
            kind.filter(HistoryEntity.SPEC::equals).ifPresent(_ -> addSpecIfPresent(target.id(), specIds));
            kind.filter(HistoryEntity.TASK::equals).ifPresent(_ -> addTaskIfPresent(target.id(), taskIds));
        }
    }

    private void discoverMilestoneItems(ProjectId project, BatchOpInput.Milestone change, Set<IssueId> issues,
            Set<SpecId> specs, Set<TaskId> tasks) {
        Set<ItemRef> selected = MilestoneLinks.from(change).items().collect(Collectors.toSet());
        List<String> ids = selected.stream().map(ItemRef::id).toList();
        for (var found : lookup.findAny(ids)) {
            String id = found.row().id();
            if (!Objects.equals(project.value(), found.row().projectId())
                    || !selected.contains(new ItemRef(found.entity(), id))) {
                continue;
            }
            switch (found.entity()) {
                case ISSUE -> issues.add(IssueId.of(id));
                case SPEC -> specs.add(SpecId.of(id));
                case TASK -> tasks.add(TaskId.of(id));
                default -> {
                }
            }
        }
    }

    /** The kind of record a save makes or edits. */
    private record SaveTarget(HistoryEntity entity, boolean create) {
    }

    /** What the save is about; empty for an entity that no save takes, which the save itself refuses. */
    private static Optional<SaveTarget> saveTarget(BatchOpInput.Save s) {
        return Tokens.find(s.entity(), EntityEditors.SAVEABLE).map(entity -> new SaveTarget(entity,
                s.expectedVersion() == null || s.expectedVersion() == 0));
    }

    /** The existing project that the fields of a save name. */
    private Optional<ProjectId> existingProject(BatchOpInput.Save s) {
        return mentionedProject(s.fields()).filter(projects::existsById);
    }

    private void discoverSave(BatchOpInput.Save s, TreeSet<ProjectId> projectIds, TreeSet<IssueId> issueIds,
            TreeSet<SpecId> specIds, Map<SpecId, ProjectId> hierarchySpecs, TreeSet<TaskId> taskIds,
            TreeSet<CriterionId> criterionIds, Map<CriterionId, Optional<ProjectId>> discoveredCriteria) {
        Optional<SaveTarget> parsed = saveTarget(s);
        if (parsed.isEmpty()) {
            return;
        }
        SaveTarget target = parsed.orElseThrow();
        existingProject(s).ifPresent(projectIds::add);
        if (target.create() || s.id() == null || s.id().isBlank()) {
            return;
        }
        switch (target.entity()) {
            case ISSUE -> addIssueIfPresent(s.id(), issueIds);
            case SPEC -> SpecId.parse(s.id()).flatMap(rows::findSpec).ifPresent(row -> {
                specIds.add(row.id());
                if (s.fields() != null && (s.fields().projectId().mentioned() || s.fields().parentId().mentioned())) {
                    projectIds.add(row.projectId());
                    hierarchySpecs.putIfAbsent(row.id(), row.projectId());
                }
            });
            // An edit that names a project may move the task, and the move deletes the milestone links of the project the
            // task leaves: that project is pinned at Tier 1 too, as a single move pins it (SaveOperation).
            case TASK -> {
                if (s.fields() != null && s.fields().projectId().mentioned()) {
                    TaskId.parse(s.id()).flatMap(rows::findTask).ifPresent(row -> {
                        taskIds.add(row.id());
                        projectIds.add(row.projectId());
                    });
                } else {
                    addTaskIfPresent(s.id(), taskIds);
                }
            }
            case CRITERION -> addCriterionWithOptionalProject(s.id(), criterionIds, projectIds, discoveredCriteria,
                    true);
            case DELIVERABLE, ISSUE_TASK, ISSUE_SPEC, SPEC_TASK, ISSUE_RELATION, CRITERION_LINK, ISSUE_CASE, MILESTONE,
                    ADR, ADR_LINK, VERIFICATION, TEST_CASE, TEST_PLAN, TEST_RUN, TEST_SCOPE, TEST_TAG,
                    RULE, RULE_PROPOSAL, RULE_ACK, ISSUE_RULE_LINK -> {
            }
        }
    }

    private void discoverTransition(BatchOpInput.Transition t, TreeSet<ProjectId> projectIds,
            TreeSet<IssueId> issueIds, TreeSet<SpecId> specIds, TreeSet<TaskId> taskIds,
            TreeSet<CriterionId> criterionIds, Map<CriterionId, Optional<ProjectId>> discoveredCriteria) {
        Optional<HistoryEntity> parsed = Tokens.find(t.entity(), STATEFUL);
        if (parsed.isEmpty()) {
            return;
        }
        switch (parsed.orElseThrow()) {
            case ISSUE -> {
                addIssueIfPresent(t.id(), issueIds);
                addIssueIfPresent(t.mergedInto(), issueIds);
            }
            case SPEC -> addSpecIfPresent(t.id(), specIds);
            case TASK -> addTaskIfPresent(t.id(), taskIds);
            case CRITERION -> addCriterionWithOptionalProject(t.id(), criterionIds, projectIds, discoveredCriteria,
                    true);
            case DELIVERABLE, ISSUE_TASK, ISSUE_SPEC, SPEC_TASK, ISSUE_RELATION, CRITERION_LINK, ISSUE_CASE, MILESTONE,
                    ADR, ADR_LINK, VERIFICATION, TEST_CASE, TEST_PLAN, TEST_RUN, TEST_SCOPE, TEST_TAG,
                    RULE, RULE_PROPOSAL, RULE_ACK, ISSUE_RULE_LINK -> {
            }
        }
    }

    private void discoverDeliverable(BatchOpInput.RecordDeliverable d, TreeSet<IssueId> issueIds,
            TreeSet<SpecId> specIds, TreeSet<TaskId> taskIds) {
        Optional<DeliverableTarget> parsed = Tokens.find(d.targetEntity(), DeliverableTarget.values());
        if (parsed.isEmpty()) {
            return;
        }
        switch (parsed.orElseThrow()) {
            case ISSUE -> addIssueIfPresent(d.targetId(), issueIds);
            case SPEC -> addSpecIfPresent(d.targetId(), specIds);
            case TASK -> addTaskIfPresent(d.targetId(), taskIds);
        }
    }

    private void discoverLink(BatchOpInput.Link l, TreeSet<ProjectId> projectIds, TreeSet<IssueId> issueIds,
            TreeSet<SpecId> specIds, TreeSet<TaskId> taskIds, TreeSet<CriterionId> criterionIds,
            Map<CriterionId, Optional<ProjectId>> discoveredCriteria) {
        if (l.kind() == null || l.kind().isBlank()) {
            return;
        }
        boolean pinCriterionProject = !Boolean.TRUE.equals(l.remove());
        switch (LinkKind.ofToken(l.kind())) {
            case ISSUE_TASK -> {
                addIssueIfPresent(l.a(), issueIds);
                addTaskIfPresent(l.b(), taskIds);
            }
            case ISSUE_SPEC -> {
                addIssueIfPresent(l.a(), issueIds);
                addSpecIfPresent(l.b(), specIds);
            }
            case SPEC_TASK -> {
                addSpecIfPresent(l.a(), specIds);
                addTaskIfPresent(l.b(), taskIds);
            }
            case CRITERION_TASK -> {
                addCriterionWithOptionalProject(l.a(), criterionIds, projectIds, discoveredCriteria,
                        pinCriterionProject);
                addTaskIfPresent(l.b(), taskIds);
            }
            case CRITERION_ISSUE -> {
                addCriterionWithOptionalProject(l.a(), criterionIds, projectIds, discoveredCriteria,
                        pinCriterionProject);
                addIssueIfPresent(l.b(), issueIds);
            }
            case CRITERION_SPEC -> {
                addCriterionWithOptionalProject(l.a(), criterionIds, projectIds, discoveredCriteria,
                        pinCriterionProject);
                addSpecIfPresent(l.b(), specIds);
            }
            case RELATION -> {
                addIssueIfPresent(l.a(), issueIds);
                addIssueIfPresent(l.b(), issueIds);
            }
            case ISSUE_RULE -> addIssueIfPresent(l.a(), issueIds);
            case TEST_CASE_MILESTONE -> findCaseProject(l.a()).ifPresent(projectIds::add);
            case TEST_CASE_SPEC -> {
                findCaseProject(l.a()).ifPresent(projectIds::add);
                addSpecIfPresent(l.b(), specIds);
            }
        }
    }

    private void addCriterionWithOptionalProject(@Nullable String raw, TreeSet<CriterionId> criterionIds,
            @Nullable TreeSet<ProjectId> projectIds, Map<CriterionId, Optional<ProjectId>> discoveredCriteria,
            boolean pinProject) {
        if (raw == null || raw.isBlank()) {
            return;
        }
        CriterionId.parse(raw).ifPresent(id -> {
            Optional<ProjectId> foundProject = discoveredCriteria.computeIfAbsent(id,
                    key -> rows.findCriterion(key).map(Criterion::projectId));
            foundProject.ifPresent(project -> {
                criterionIds.add(id);
                if (pinProject) {
                    Objects.requireNonNull(projectIds).add(project);
                }
            });
        });
    }

    private void discoverCorrect(BatchOpInput.Correct c, TreeSet<ProjectId> projectIds, TreeSet<IssueId> issueIds,
            TreeSet<SpecId> specIds, TreeSet<TaskId> taskIds, TreeSet<CriterionId> criterionIds,
            Map<CriterionId, Optional<ProjectId>> discoveredCriteria) {
        for (CorrectOperation.EndpointRef ref : correctOperation.referencedEndpoints(c.historyId())) {
            switch (ref) {
                case CorrectOperation.EndpointRef.IssueRef r -> rows.findIssue(r.id())
                        .ifPresent(row -> issueIds.add(row.id()));
                case CorrectOperation.EndpointRef.SpecRef r -> rows.findSpec(r.id())
                        .ifPresent(row -> specIds.add(row.id()));
                case CorrectOperation.EndpointRef.TaskRef r -> rows.findTask(r.id())
                        .ifPresent(row -> taskIds.add(row.id()));
                case CorrectOperation.EndpointRef.CriterionRef r -> addCriterionWithOptionalProject(r.id().value(),
                        criterionIds, null, discoveredCriteria, false);
                // a row of a decision record pins the project of the record, as the single correction does
                case CorrectOperation.EndpointRef.AdrRef r -> projectIds.add(r.project());
            }
        }
    }

    /** The targets of each operation, in the order of the operations. */
    private List<Set<Target>> collectGrantTargets(List<BatchOpInput> ops, Map<String, ProjectId> issueProjects,
            Map<String, ProjectId> specProjects, Map<String, ProjectId> taskProjects,
            Map<String, ProjectId> criterionProjects) {
        List<Set<Target>> targetsByOp = new ArrayList<>(ops.size());
        for (BatchOpInput op : ops) {
            Set<Target> targets = new LinkedHashSet<>();
            switch (op) {
                case BatchOpInput.Save s -> collectSaveTargets(s, issueProjects, specProjects, taskProjects,
                        criterionProjects, targets);
                case BatchOpInput.Transition t -> collectTransitionTargets(t, issueProjects, specProjects,
                        taskProjects, criterionProjects, targets);
                case BatchOpInput.RecordDeliverable d -> collectDeliverableTargets(d, issueProjects, specProjects,
                        taskProjects, targets);
                case BatchOpInput.RecordCase c -> resolveIssueProject(c.issueId(), issueProjects)
                        .ifPresent(p -> targets.add(new Target(p, Scope.ISSUE_UPDATE)));
                case BatchOpInput.Link l -> collectLinkTargets(l, issueProjects, specProjects, taskProjects,
                        criterionProjects, targets);
                case BatchOpInput.Correct c -> collectCorrectTargets(c, issueProjects, specProjects, taskProjects,
                        criterionProjects, targets);
                case BatchOpInput.Milestone m -> projectId(m.projectId())
                        .ifPresent(p -> targets.addAll(MilestoneLinks.from(m).targets(p, m)));
                case BatchOpInput.RecordVerification v -> projectId(v.projectId())
                        .ifPresent(p -> targets.add(new Target(p, Scope.VERIFICATION_REC)));
                case BatchOpInput.TestScope t -> projectId(t.projectId())
                        .ifPresent(p -> targets.add(new Target(p, Scope.TEST_SCOPE)));
                case BatchOpInput.TestWaiver w -> projectId(w.projectId())
                        .ifPresent(p -> targets.add(new Target(p, Scope.TEST_SCOPE)));
                case BatchOpInput.TestTag t -> projectId(t.projectId())
                        .ifPresent(p -> targets.add(new Target(p, Scope.TEST_SYNC)));
                case BatchOpInput.TestCaseSave tc -> projectId(tc.projectId())
                        .ifPresent(p -> {
                            targets.add(new Target(p, Scope.TEST_SYNC));
                            if (!specIds(tc).isEmpty()) {
                                targets.add(new Target(p, Scope.SPEC_UPDATE));
                            }
                        });
            }
            targetsByOp.add(targets);
        }
        return targetsByOp;
    }

    private void collectSaveTargets(BatchOpInput.Save s, Map<String, ProjectId> issueProjects,
            Map<String, ProjectId> specProjects, Map<String, ProjectId> taskProjects,
            Map<String, ProjectId> criterionProjects, Set<Target> targets) {
        Optional<SaveTarget> parsed = saveTarget(s);
        if (parsed.isEmpty()) {
            return;
        }
        SaveTarget target = parsed.orElseThrow();
        HistoryEntity entity = target.entity();
        Scope scope = target.create() ? entity.createScope() : entity.updateScope();
        Optional<ProjectId> mentionedProject = existingProject(s);
        if (target.create()) {
            mentionedProject.ifPresent(p -> {
                targets.add(new Target(p, scope));
                if (s.id() != null && !s.id().isBlank()) {
                    switch (entity) {
                        case ISSUE -> issueProjects.put(s.id(), p);
                        case SPEC -> specProjects.put(s.id(), p);
                        case TASK -> taskProjects.put(s.id(), p);
                        case CRITERION -> criterionProjects.put(s.id(), p);
                        case DELIVERABLE, ISSUE_TASK, ISSUE_SPEC, SPEC_TASK, ISSUE_RELATION, CRITERION_LINK,
                                ISSUE_CASE, MILESTONE, ADR, ADR_LINK, VERIFICATION, TEST_CASE, TEST_PLAN, TEST_RUN,
                                TEST_SCOPE, TEST_TAG, RULE, RULE_PROPOSAL, RULE_ACK, ISSUE_RULE_LINK -> {
                        }
                    }
                }
            });
            return;
        }
        if (s.id() == null || s.id().isBlank()) {
            return;
        }
        currentProject(entity, s.id(), issueProjects, specProjects, taskProjects, criterionProjects)
                .ifPresent(p -> targets.add(new Target(p, scope)));
        if (entity != HistoryEntity.ISSUE && mentionedProject.isPresent()) {
            ProjectId dest = mentionedProject.orElseThrow();
            targets.add(new Target(dest, scope));
            switch (entity) {
                case SPEC -> specProjects.put(s.id(), dest);
                case TASK -> taskProjects.put(s.id(), dest);
                case CRITERION -> criterionProjects.put(s.id(), dest);
                case DELIVERABLE, ISSUE_TASK, ISSUE_SPEC, SPEC_TASK, ISSUE_RELATION, CRITERION_LINK,
                        ISSUE_CASE, MILESTONE, ADR, ADR_LINK, VERIFICATION, TEST_CASE, TEST_PLAN, TEST_RUN,
                        TEST_SCOPE, TEST_TAG, RULE, RULE_PROPOSAL, RULE_ACK, ISSUE_RULE_LINK -> {
                }
            }
        }
    }

    /** The project of a stored record, or of one that an earlier operation of the batch makes or moves. */
    private Optional<ProjectId> currentProject(HistoryEntity entity, String id, Map<String, ProjectId> issueProjects,
            Map<String, ProjectId> specProjects, Map<String, ProjectId> taskProjects,
            Map<String, ProjectId> criterionProjects) {
        return switch (entity) {
            case ISSUE -> resolveIssueProject(id, issueProjects);
            case SPEC -> resolveSpecProject(id, specProjects);
            case TASK -> resolveTaskProject(id, taskProjects);
            case CRITERION -> resolveCriterionProject(id, criterionProjects);
            case DELIVERABLE, ISSUE_TASK, ISSUE_SPEC, SPEC_TASK, ISSUE_RELATION, CRITERION_LINK, ISSUE_CASE, MILESTONE,
                    ADR, ADR_LINK, VERIFICATION, TEST_CASE, TEST_PLAN, TEST_RUN, TEST_SCOPE, TEST_TAG,
                    RULE, RULE_PROPOSAL, RULE_ACK, ISSUE_RULE_LINK ->
                Optional.empty();
        };
    }

    private void collectTransitionTargets(BatchOpInput.Transition t, Map<String, ProjectId> issueProjects,
            Map<String, ProjectId> specProjects, Map<String, ProjectId> taskProjects,
            Map<String, ProjectId> criterionProjects, Set<Target> targets) {
        Optional<HistoryEntity> parsed = Tokens.find(t.entity(), STATEFUL);
        if (parsed.isEmpty()) {
            return;
        }
        HistoryEntity entity = parsed.orElseThrow();
        // Batches always run on Channel.AUTHOR (Scope.VERIFY is rejected by VERIFY_NEEDS_REVIEWER_LOGIN)
        currentProject(entity, t.id(), issueProjects, specProjects, taskProjects, criterionProjects)
                .ifPresent(p -> targets.add(new Target(p, entity.updateScope())));
        if (entity == HistoryEntity.ISSUE && Tokens.find(t.to(), IssueStatus.values()).filter(s -> s == IssueStatus.MERGED)
                .isPresent()) {
            resolveIssueProject(t.mergedInto(), issueProjects)
                    .ifPresent(p -> targets.add(new Target(p, HistoryEntity.ISSUE.updateScope())));
        }
    }

    private void collectDeliverableTargets(BatchOpInput.RecordDeliverable d, Map<String, ProjectId> issueProjects,
            Map<String, ProjectId> specProjects, Map<String, ProjectId> taskProjects, Set<Target> targets) {
        Optional<DeliverableTarget> parsed = Tokens.find(d.targetEntity(), DeliverableTarget.values());
        if (parsed.isEmpty()) {
            return;
        }
        Optional<ProjectId> project = switch (parsed.orElseThrow()) {
            case ISSUE -> resolveIssueProject(d.targetId(), issueProjects);
            case SPEC -> resolveSpecProject(d.targetId(), specProjects);
            case TASK -> resolveTaskProject(d.targetId(), taskProjects);
        };
        project.ifPresent(p -> {
            boolean completes = Boolean.TRUE.equals(d.markDone());
            targets.addAll(RecordDeliverableOperation.targets(p, parsed.orElseThrow(), false, completes));
            targets.addAll(RecordDeliverableOperation.targets(p, parsed.orElseThrow(), true, completes));
        });
    }

    private void collectLinkTargets(BatchOpInput.Link l, Map<String, ProjectId> issueProjects,
            Map<String, ProjectId> specProjects, Map<String, ProjectId> taskProjects,
            Map<String, ProjectId> criterionProjects, Set<Target> targets) {
        if (l.kind() == null || l.kind().isBlank()) {
            return;
        }
        switch (LinkKind.ofToken(l.kind())) {
            case ISSUE_TASK -> {
                resolveIssueProject(l.a(), issueProjects).ifPresent(p -> targets.add(new Target(p, Scope.ISSUE_UPDATE)));
                resolveTaskProject(l.b(), taskProjects).ifPresent(p -> targets.add(new Target(p, Scope.ISSUE_UPDATE)));
            }
            case ISSUE_SPEC -> {
                resolveIssueProject(l.a(), issueProjects).ifPresent(p -> targets.add(new Target(p, Scope.SPEC_UPDATE)));
                resolveSpecProject(l.b(), specProjects).ifPresent(p -> targets.add(new Target(p, Scope.SPEC_UPDATE)));
            }
            case SPEC_TASK -> {
                resolveSpecProject(l.a(), specProjects).ifPresent(p -> targets.add(new Target(p, Scope.SPEC_UPDATE)));
                resolveTaskProject(l.b(), taskProjects).ifPresent(p -> targets.add(new Target(p, Scope.SPEC_UPDATE)));
            }
            case CRITERION_TASK -> {
                resolveCriterionProject(l.a(), criterionProjects).ifPresent(p -> targets.add(new Target(p, Scope.CRITERION_UPDATE)));
                resolveTaskProject(l.b(), taskProjects).ifPresent(p -> targets.add(new Target(p, Scope.CRITERION_UPDATE)));
            }
            case CRITERION_ISSUE -> {
                resolveCriterionProject(l.a(), criterionProjects).ifPresent(p -> targets.add(new Target(p, Scope.CRITERION_UPDATE)));
                resolveIssueProject(l.b(), issueProjects).ifPresent(p -> targets.add(new Target(p, Scope.CRITERION_UPDATE)));
            }
            case CRITERION_SPEC -> {
                resolveCriterionProject(l.a(), criterionProjects).ifPresent(p -> targets.add(new Target(p, Scope.CRITERION_UPDATE)));
                resolveSpecProject(l.b(), specProjects).ifPresent(p -> targets.add(new Target(p, Scope.CRITERION_UPDATE)));
            }
            case RELATION -> {
                resolveIssueProject(l.a(), issueProjects).ifPresent(p -> targets.add(new Target(p, Scope.ISSUE_UPDATE)));
                resolveIssueProject(l.b(), issueProjects).ifPresent(p -> targets.add(new Target(p, Scope.ISSUE_UPDATE)));
            }
            case ISSUE_RULE -> resolveIssueProject(l.a(), issueProjects)
                    .ifPresent(p -> targets.add(new Target(p, Scope.ISSUE_UPDATE)));
            case TEST_CASE_MILESTONE -> resolveCaseProject(l.a())
                    .ifPresent(p -> targets.add(new Target(p, Scope.TEST_SYNC)));
            case TEST_CASE_SPEC -> {
                resolveCaseProject(l.a()).ifPresent(p -> targets.add(new Target(p, Scope.TEST_SYNC)));
                resolveSpecProject(l.b(), specProjects).ifPresent(p -> targets.add(new Target(p, Scope.SPEC_UPDATE)));
            }
        }
    }

    private Optional<ProjectId> resolveCaseProject(@Nullable String raw) {
        return findCaseProject(raw).or(() -> raw == null ? Optional.empty() : projectByPrefix(raw.strip(), "-TC-"));
    }

    private Optional<ProjectId> findCaseProject(@Nullable String raw) {
        return raw == null || raw.isBlank() ? Optional.empty()
                : testCases.findCase(raw.strip()).map(c -> ProjectId.of(c.projectId()));
    }

    private void collectCorrectTargets(BatchOpInput.Correct c, Map<String, ProjectId> issueProjects,
            Map<String, ProjectId> specProjects, Map<String, ProjectId> taskProjects,
            Map<String, ProjectId> criterionProjects, Set<Target> targets) {
        for (CorrectOperation.EndpointRef ref : correctOperation.referencedEndpoints(c.historyId())) {
            switch (ref) {
                case CorrectOperation.EndpointRef.IssueRef r -> resolveIssueProject(r.id().value(), issueProjects)
                        .ifPresent(p -> targets.add(new Target(p, r.scope())));
                case CorrectOperation.EndpointRef.SpecRef r -> resolveSpecProject(r.id().value(), specProjects)
                        .ifPresent(p -> targets.add(new Target(p, r.scope())));
                case CorrectOperation.EndpointRef.TaskRef r -> resolveTaskProject(r.id().value(), taskProjects)
                        .ifPresent(p -> targets.add(new Target(p, r.scope())));
                case CorrectOperation.EndpointRef.CriterionRef r ->
                    resolveCriterionProject(r.id().value(), criterionProjects)
                            .ifPresent(p -> targets.add(new Target(p, r.scope())));
                case CorrectOperation.EndpointRef.AdrRef r -> targets.add(new Target(r.project(), r.scope()));
            }
        }
    }

    private Optional<ProjectId> resolveIssueProject(@Nullable String raw, Map<String, ProjectId> known) {
        if (raw == null || raw.isBlank()) {
            return Optional.empty();
        }
        ProjectId cached = known.get(raw);
        if (cached != null) {
            return Optional.of(cached);
        }
        return IssueId.parse(raw).flatMap(id -> projects.findByCode(id.projectCode()).map(Project::id));
    }

    private Optional<ProjectId> resolveSpecProject(@Nullable String raw, Map<String, ProjectId> known) {
        if (raw == null || raw.isBlank()) {
            return Optional.empty();
        }
        ProjectId cached = known.get(raw);
        if (cached != null) {
            return Optional.of(cached);
        }
        return projectByPrefix(raw, "-S-");
    }

    private Optional<ProjectId> resolveTaskProject(@Nullable String raw, Map<String, ProjectId> known) {
        if (raw == null || raw.isBlank()) {
            return Optional.empty();
        }
        ProjectId cached = known.get(raw);
        if (cached != null) {
            return Optional.of(cached);
        }
        return projectByPrefix(raw, "-T-");
    }

    private Optional<ProjectId> resolveCriterionProject(@Nullable String raw, Map<String, ProjectId> known) {
        if (raw == null || raw.isBlank()) {
            return Optional.empty();
        }
        return Optional.ofNullable(known.get(raw));
    }

    private Optional<ProjectId> projectByPrefix(String raw, String separator) {
        int idx = raw.indexOf(separator);
        if (idx <= 0) {
            return Optional.empty();
        }
        String prefix = raw.substring(0, idx);
        if (!ProjectCode.FORMAT.matcher(prefix).matches()) {
            return Optional.empty();
        }
        return projects.findByCode(ProjectCode.of(prefix)).map(Project::id);
    }

    // An id that an earlier operation of the batch already found is not read again: the discovery is read-only and runs before any
    // operation, so the row cannot change between the two reads.
    private void addIssueIfPresent(@Nullable String raw, TreeSet<IssueId> ids) {
        if (raw != null && !raw.isBlank()) {
            IssueId.parse(raw).filter(id -> !ids.contains(id)).flatMap(rows::findIssue).ifPresent(row -> ids.add(row.id()));
        }
    }

    private void addSpecIfPresent(@Nullable String raw, TreeSet<SpecId> ids) {
        if (raw != null && !raw.isBlank()) {
            SpecId.parse(raw).filter(id -> !ids.contains(id)).flatMap(rows::findSpec).ifPresent(row -> ids.add(row.id()));
        }
    }

    private void addTaskIfPresent(@Nullable String raw, TreeSet<TaskId> ids) {
        if (raw != null && !raw.isBlank()) {
            TaskId.parse(raw).filter(id -> !ids.contains(id)).flatMap(rows::findTask).ifPresent(row -> ids.add(row.id()));
        }
    }

    private static Optional<ProjectId> mentionedProject(@Nullable FieldsInput fields) {
        if (fields == null) {
            return Optional.empty();
        }
        return projectId(fields.projectId().orNull());
    }

    private static Optional<ProjectId> projectId(@Nullable String text) {
        if (text != null && !text.isBlank() && ProjectId.FORMAT.matcher(text).matches()) {
            return Optional.of(ProjectId.of(text));
        }
        return Optional.empty();
    }
}
