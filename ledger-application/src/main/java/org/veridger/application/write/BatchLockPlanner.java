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
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.veridger.application.admin.MilestoneService.ItemRef;
import org.veridger.application.gate.Target;
import org.veridger.application.gate.WriteGate;
import org.veridger.database.repository.CommonCodeRepository;
import org.veridger.database.repository.EntityLookupRepository;
import org.veridger.database.repository.ProjectRepository;
import org.veridger.database.repository.TestCaseRepository;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.ConflictException;
import org.veridger.domain.model.CodeCatalog;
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
 * {@code project (id asc) -> issue -> spec -> task -> session_grant -> common_code ->
 * test_ms_summary (milestone_id asc)}.
 */
@Component
@RequiredArgsConstructor
class BatchLockPlanner {

    private static final HistoryEntity[] STATEFUL = {
        HistoryEntity.ISSUE, HistoryEntity.SPEC, HistoryEntity.TASK
    };

    /** The kinds a verification record can be about. */
    static final HistoryEntity[] VERIFICATION_TARGETS = {HistoryEntity.ISSUE, HistoryEntity.SPEC, HistoryEntity.TASK};

    private final Rows rows;
    private final ProjectRepository projects;
    private final CorrectOperation correctOperation;
    private final WriteGate gate;
    private final CommonCodeRepository codes;
    private final EntityLookupRepository lookup;
    private final TestCaseRepository testCases;
    private final BatchMilestonePins milestonePins;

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

        // Phase 0: read-only discovery of all existing entities & projects touched by the batch
        for (BatchOpInput op : ops) {
            discoverEntities(op, projectIds, issueIds, specIds, hierarchySpecs, taskIds);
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

        // Phase 1.5: collect all (project, scope) targets after Phase 1 pins and lock live grants once in canonical order
        List<Set<Target>> targetsByOp = collectGrantTargets(ops, issueProjects, specProjects, taskProjects);
        Set<Target> candidates = new LinkedHashSet<>();
        targetsByOp.forEach(candidates::addAll);
        Set<Target> authorized = gate.authorizeAvailable(author, candidates);

        // Phase 1.6: the codes of the relation kinds that the batch writes, in the order of their characters
        Map<String, CodeDirection> heldKinds = holdRelationKinds(ops);

        // Phase 1.7: pre-lock test_ms_summary rows in canonical ascending (project_id, milestone_id) order
        milestonePins.pin(ops, targetsByOp, authorized);

        return new BatchBuffer(projectIds, issueIds, specIds, taskIds, authorized, heldKinds);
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
            TreeSet<SpecId> specIds, Map<SpecId, ProjectId> hierarchySpecs, TreeSet<TaskId> taskIds) {
        switch (op) {
            case BatchOpInput.Save s -> discoverSave(s, projectIds, issueIds, specIds, hierarchySpecs, taskIds);
            case BatchOpInput.Transition t -> discoverTransition(t, issueIds, specIds, taskIds);
            case BatchOpInput.RecordDeliverable d -> discoverDeliverable(d, issueIds, specIds, taskIds);
            case BatchOpInput.RecordCase c -> addIssueIfPresent(c.issueId(), issueIds);
            case BatchOpInput.Link l -> discoverLink(l, projectIds, issueIds, specIds, taskIds);
            case BatchOpInput.Correct c -> discoverCorrect(c, projectIds, issueIds, specIds, taskIds);
            case BatchOpInput.Milestone m -> projectId(m.projectId()).filter(projects::existsById).ifPresent(project -> {
                projectIds.add(project);
                discoverMilestoneItems(project, m, issueIds, specIds, taskIds);
            });
            case BatchOpInput.RecordVerification v -> discoverVerification(v, projectIds, issueIds, specIds, taskIds);
            // a test scope, tag, or case save writes under the row of its project
            case BatchOpInput.TestScope t -> projectId(t.projectId()).filter(projects::existsById).ifPresent(projectIds::add);
            case BatchOpInput.TestTag t -> projectId(t.projectId()).filter(projects::existsById).ifPresent(projectIds::add);
            case BatchOpInput.TestCaseSave tc -> {
                projectId(tc.projectId()).filter(projects::existsById).ifPresent(projectIds::add);
                specIds(tc).forEach(raw -> BatchMilestonePins.given(raw).ifPresent(id -> addSpecIfPresent(id, specIds)));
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
            TreeSet<SpecId> specIds, Map<SpecId, ProjectId> hierarchySpecs, TreeSet<TaskId> taskIds) {
        Optional<SaveTarget> parsed = saveTarget(s);
        if (parsed.isEmpty()) {
            return;
        }
        SaveTarget target = parsed.orElseThrow();
        existingProject(s).ifPresent(projectIds::add);
        if (target.create()) {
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
            case DELIVERABLE, ISSUE_TASK, ISSUE_SPEC, SPEC_TASK, ISSUE_RELATION, CRITERION, CRITERION_LINK, ISSUE_CASE, MILESTONE,
                    ADR, ADR_LINK, VERIFICATION, TEST_CASE, TEST_PLAN, TEST_RUN, TEST_SCOPE, TEST_TAG,
                    RULE, RULE_PROPOSAL, RULE_ACK, ISSUE_RULE_LINK -> {
            }
        }
    }

    private void discoverTransition(BatchOpInput.Transition t, TreeSet<IssueId> issueIds, TreeSet<SpecId> specIds,
            TreeSet<TaskId> taskIds) {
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
            case DELIVERABLE, ISSUE_TASK, ISSUE_SPEC, SPEC_TASK, ISSUE_RELATION, CRITERION, CRITERION_LINK, ISSUE_CASE, MILESTONE,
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
            TreeSet<SpecId> specIds, TreeSet<TaskId> taskIds) {
        if (l.kind() == null || BatchMilestonePins.given(l.kind()).isEmpty()) {
            return;
        }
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

    private void discoverCorrect(BatchOpInput.Correct c, TreeSet<ProjectId> projectIds, TreeSet<IssueId> issueIds,
            TreeSet<SpecId> specIds, TreeSet<TaskId> taskIds) {
        for (CorrectOperation.EndpointRef ref : correctOperation.referencedEndpoints(c.historyId())) {
            switch (ref) {
                case CorrectOperation.EndpointRef.IssueRef r -> rows.findIssue(r.id())
                        .ifPresent(row -> issueIds.add(row.id()));
                case CorrectOperation.EndpointRef.SpecRef r -> rows.findSpec(r.id())
                        .ifPresent(row -> specIds.add(row.id()));
                case CorrectOperation.EndpointRef.TaskRef r -> rows.findTask(r.id())
                        .ifPresent(row -> taskIds.add(row.id()));
                // a row of a decision record pins the project of the record, as the single correction does
                case CorrectOperation.EndpointRef.AdrRef r -> projectIds.add(r.project());
            }
        }
    }

    /** The targets of each operation, in the order of the operations. */
    private List<Set<Target>> collectGrantTargets(List<BatchOpInput> ops, Map<String, ProjectId> issueProjects,
            Map<String, ProjectId> specProjects, Map<String, ProjectId> taskProjects) {
        List<Set<Target>> targetsByOp = new ArrayList<>(ops.size());
        for (BatchOpInput op : ops) {
            Set<Target> targets = new LinkedHashSet<>();
            switch (op) {
                case BatchOpInput.Save s -> collectSaveTargets(s, issueProjects, specProjects, taskProjects, targets);
                case BatchOpInput.Transition t -> collectTransitionTargets(t, issueProjects, specProjects,
                        taskProjects, targets);
                case BatchOpInput.RecordDeliverable d -> collectDeliverableTargets(d, issueProjects, specProjects,
                        taskProjects, targets);
                case BatchOpInput.RecordCase c -> resolveIssueProject(c.issueId(), issueProjects)
                        .ifPresent(p -> targets.add(new Target(p, Scope.ISSUE_UPDATE)));
                case BatchOpInput.Link l -> collectLinkTargets(l, issueProjects, specProjects, taskProjects, targets);
                case BatchOpInput.Correct c -> collectCorrectTargets(c, issueProjects, specProjects, taskProjects, targets);
                case BatchOpInput.Milestone m -> projectId(m.projectId())
                        .ifPresent(p -> targets.addAll(MilestoneLinks.from(m).targets(p, m)));
                case BatchOpInput.RecordVerification v -> projectId(v.projectId())
                        .ifPresent(p -> targets.add(new Target(p, Scope.VERIFICATION_REC)));
                case BatchOpInput.TestScope t -> projectId(t.projectId())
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
            Map<String, ProjectId> specProjects, Map<String, ProjectId> taskProjects, Set<Target> targets) {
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
                if (s.id() != null && BatchMilestonePins.given(s.id()).isPresent()) {
                    switch (entity) {
                        case ISSUE -> issueProjects.put(s.id(), p);
                        case SPEC -> specProjects.put(s.id(), p);
                        case TASK -> taskProjects.put(s.id(), p);
                        case DELIVERABLE, ISSUE_TASK, ISSUE_SPEC, SPEC_TASK, ISSUE_RELATION, CRITERION, CRITERION_LINK,
                                ISSUE_CASE, MILESTONE, ADR, ADR_LINK, VERIFICATION, TEST_CASE, TEST_PLAN, TEST_RUN,
                                TEST_SCOPE, TEST_TAG, RULE, RULE_PROPOSAL, RULE_ACK, ISSUE_RULE_LINK -> {
                        }
                    }
                }
            });
            return;
        }
        if (s.id() == null || BatchMilestonePins.given(s.id()).isEmpty()) {
            return;
        }
        currentProject(entity, s.id(), issueProjects, specProjects, taskProjects)
                .ifPresent(p -> targets.add(new Target(p, scope)));
        if (entity != HistoryEntity.ISSUE && mentionedProject.isPresent()) {
            ProjectId dest = mentionedProject.orElseThrow();
            targets.add(new Target(dest, scope));
            switch (entity) {
                case SPEC -> specProjects.put(s.id(), dest);
                case TASK -> taskProjects.put(s.id(), dest);
                case DELIVERABLE, ISSUE_TASK, ISSUE_SPEC, SPEC_TASK, ISSUE_RELATION, CRITERION, CRITERION_LINK,
                        ISSUE_CASE, MILESTONE, ADR, ADR_LINK, VERIFICATION, TEST_CASE, TEST_PLAN, TEST_RUN,
                        TEST_SCOPE, TEST_TAG, RULE, RULE_PROPOSAL, RULE_ACK, ISSUE_RULE_LINK -> {
                }
            }
        }
    }

    /** The project of a stored record, or of one that an earlier operation of the batch makes or moves. */
    private Optional<ProjectId> currentProject(HistoryEntity entity, String id, Map<String, ProjectId> issueProjects,
            Map<String, ProjectId> specProjects, Map<String, ProjectId> taskProjects) {
        return switch (entity) {
            case ISSUE -> resolveIssueProject(id, issueProjects);
            case SPEC -> resolveSpecProject(id, specProjects);
            case TASK -> resolveTaskProject(id, taskProjects);
            case DELIVERABLE, ISSUE_TASK, ISSUE_SPEC, SPEC_TASK, ISSUE_RELATION, CRITERION, CRITERION_LINK, ISSUE_CASE, MILESTONE,
                    ADR, ADR_LINK, VERIFICATION, TEST_CASE, TEST_PLAN, TEST_RUN, TEST_SCOPE, TEST_TAG,
                    RULE, RULE_PROPOSAL, RULE_ACK, ISSUE_RULE_LINK ->
                Optional.empty();
        };
    }

    private void collectTransitionTargets(BatchOpInput.Transition t, Map<String, ProjectId> issueProjects,
            Map<String, ProjectId> specProjects, Map<String, ProjectId> taskProjects, Set<Target> targets) {
        Optional<HistoryEntity> parsed = Tokens.find(t.entity(), STATEFUL);
        if (parsed.isEmpty()) {
            return;
        }
        HistoryEntity entity = parsed.orElseThrow();
        // Batches always run on Channel.AUTHOR (Scope.VERIFY is rejected by VERIFY_NEEDS_REVIEWER_LOGIN)
        currentProject(entity, t.id(), issueProjects, specProjects, taskProjects)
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
            Map<String, ProjectId> specProjects, Map<String, ProjectId> taskProjects, Set<Target> targets) {
        if (l.kind() == null || BatchMilestonePins.given(l.kind()).isEmpty()) {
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
        return findCaseProject(raw).or(() -> BatchMilestonePins.given(raw).flatMap(id -> projectByPrefix(id, "-TC-")));
    }

    private Optional<ProjectId> findCaseProject(@Nullable String raw) {
        return BatchMilestonePins.given(raw).flatMap(testCases::findCase).map(c -> ProjectId.of(c.projectId()));
    }

    private void collectCorrectTargets(BatchOpInput.Correct c, Map<String, ProjectId> issueProjects,
            Map<String, ProjectId> specProjects, Map<String, ProjectId> taskProjects, Set<Target> targets) {
        for (CorrectOperation.EndpointRef ref : correctOperation.referencedEndpoints(c.historyId())) {
            switch (ref) {
                case CorrectOperation.EndpointRef.IssueRef r -> resolveIssueProject(r.id().value(), issueProjects)
                        .ifPresent(p -> targets.add(new Target(p, r.scope())));
                case CorrectOperation.EndpointRef.SpecRef r -> resolveSpecProject(r.id().value(), specProjects)
                        .ifPresent(p -> targets.add(new Target(p, r.scope())));
                case CorrectOperation.EndpointRef.TaskRef r -> resolveTaskProject(r.id().value(), taskProjects)
                        .ifPresent(p -> targets.add(new Target(p, r.scope())));
                case CorrectOperation.EndpointRef.AdrRef r -> targets.add(new Target(r.project(), r.scope()));
            }
        }
    }

    private Optional<ProjectId> resolveIssueProject(@Nullable String raw, Map<String, ProjectId> known) {
        if (raw == null) {
            return Optional.empty();
        }
        ProjectId cached = known.get(raw);
        if (cached != null) {
            return Optional.of(cached);
        }
        return IssueId.parse(raw).flatMap(id -> projects.findByCode(id.projectCode()).map(Project::id));
    }

    private Optional<ProjectId> resolveSpecProject(@Nullable String raw, Map<String, ProjectId> known) {
        if (raw == null) {
            return Optional.empty();
        }
        ProjectId cached = known.get(raw);
        if (cached != null) {
            return Optional.of(cached);
        }
        return projectByPrefix(raw, "-S-");
    }

    private Optional<ProjectId> resolveTaskProject(@Nullable String raw, Map<String, ProjectId> known) {
        if (raw == null) {
            return Optional.empty();
        }
        ProjectId cached = known.get(raw);
        if (cached != null) {
            return Optional.of(cached);
        }
        return projectByPrefix(raw, "-T-");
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
        IssueId.parse(raw).filter(id -> !ids.contains(id)).flatMap(rows::findIssue).ifPresent(row -> ids.add(row.id()));
    }

    private void addSpecIfPresent(@Nullable String raw, TreeSet<SpecId> ids) {
        SpecId.parse(raw).filter(id -> !ids.contains(id)).flatMap(rows::findSpec).ifPresent(row -> ids.add(row.id()));
    }

    private void addTaskIfPresent(@Nullable String raw, TreeSet<TaskId> ids) {
        TaskId.parse(raw).filter(id -> !ids.contains(id)).flatMap(rows::findTask).ifPresent(row -> ids.add(row.id()));
    }

    static Optional<ProjectId> mentionedProject(@Nullable FieldsInput fields) {
        if (fields == null) {
            return Optional.empty();
        }
        return projectId(fields.projectId().orNull());
    }

    static Optional<ProjectId> projectId(@Nullable String text) {
        if (text != null && ProjectId.FORMAT.matcher(text).matches()) {
            return Optional.of(ProjectId.of(text));
        }
        return Optional.empty();
    }
}
