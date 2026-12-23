// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.function.LongFunction;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;
import org.veridger.application.admin.MilestoneRefs;
import org.veridger.application.admin.MilestoneService;
import org.veridger.application.gate.Resolution;
import org.veridger.application.gate.Target;
import org.veridger.application.gate.WriteGate;
import org.veridger.application.history.ChangeSet;
import org.veridger.application.history.HistoryWriter;
import org.veridger.application.history.Snapshot;
import org.veridger.application.receipt.ReceiptService;
import org.veridger.application.write.WriteResult.SaveResult;
import org.veridger.database.repository.CriterionRepository;
import org.veridger.database.repository.IdAllocator;
import org.veridger.database.repository.IssueRepository;
import org.veridger.database.repository.MilestoneRepository;
import org.veridger.database.repository.SpecRepository;
import org.veridger.database.repository.TaskRepository;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.ConflictException;
import org.veridger.domain.error.TransitionCode;
import org.veridger.domain.error.TransitionException;
import org.veridger.domain.error.ValidationCode;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationIssue;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.Criterion;
import org.veridger.domain.model.CriterionFields;
import org.veridger.domain.model.EntityFields;
import org.veridger.domain.model.Issue;
import org.veridger.domain.model.IssueFields;
import org.veridger.domain.model.Project;
import org.veridger.domain.model.ReceiptOperation;
import org.veridger.domain.model.Spec;
import org.veridger.domain.model.SpecFields;
import org.veridger.domain.model.Task;
import org.veridger.domain.model.TaskFields;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.Channel;
import org.veridger.domain.rule.HistoryOp;
import org.veridger.domain.rule.LockOrder;
import org.veridger.domain.rule.MilestoneStatus;
import org.veridger.domain.rule.Scope;
import org.veridger.domain.rule.SpecStatus;
import org.veridger.domain.rule.TaskState;
import org.veridger.domain.value.CanonicalPayload;
import org.veridger.domain.value.CriterionId;
import org.veridger.domain.value.IssueId;
import org.veridger.domain.value.MilestoneIds;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.SpecId;
import org.veridger.domain.value.TaskId;
import org.veridger.domain.value.TextRule;
import org.veridger.domain.value.Tokens;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Component;

/** Creates (expected version 0) or edits an issue, specification, task, or milestone criterion. */
@Component
public class SaveOperation extends WriteOperation<SaveCommand, SaveResult> {

    private static final String CLEARED = "\u0000";
    /** The keys that name the milestone of a criterion. */
    private static final Set<String> MILESTONE_KEYS = Set.of("milestone", MilestoneIds.FIELD);

    private final WriteGate gate;
    private final EntityEditors editors;
    private final Rows rows;
    private final CodeRules codeRules;
    private final IssueRepository issues;
    private final SpecRepository specs;
    private final TaskRepository tasks;
    private final CriterionRepository criteria;
    private final IdAllocator ids;
    private final HistoryWriter history;
    private final MilestoneRepository milestones;
    private final MilestoneRefs milestoneRefs;
    private final TestCaseSpecs testCaseSpecs;
    private final TestScopeOperation testScopes;
    private final Clock clock;

    public SaveOperation(WriteGate gate, ReceiptService receipts, EntityEditors editors, Rows rows,
            CodeRules codeRules, IssueRepository issues, SpecRepository specs, TaskRepository tasks,
            CriterionRepository criteria, IdAllocator ids, HistoryWriter history, Clock clock,
            MilestoneRepository milestones, MilestoneRefs milestoneRefs, TestCaseSpecs testCaseSpecs,
            TestScopeOperation testScopes) {
        super(gate, receipts, ReceiptOperation.SAVE, SaveResult.class);
        this.gate = gate;
        this.editors = editors;
        this.rows = rows;
        this.codeRules = codeRules;
        this.issues = issues;
        this.specs = specs;
        this.tasks = tasks;
        this.criteria = criteria;
        this.ids = ids;
        this.history = history;
        this.milestones = milestones;
        this.milestoneRefs = milestoneRefs;
        this.testCaseSpecs = testCaseSpecs;
        this.testScopes = testScopes;
        this.clock = clock;
    }

    @Override
    protected Resolution resolve(SaveCommand c) {
        HistoryEntity entity = entity(c.entity());
        String project = c.mentionedProject();
        boolean projectNamed = project != null && !project.isBlank();
        if (c.isCreate()) {
            if (!projectNamed) {
                throw ValidationException.invalid("project_id", ValidationReason.REQUIRED);
            }
            return Resolution.of(new Target(ProjectId.of(project), entity.createScope()));
        }
        String id = c.requireId();
        Scope scope = entity.updateScope();
        Resolution edited = switch (entity) {
            case ISSUE -> rows.issueTarget(IssueId.of(id), scope);
            case SPEC -> rows.specTarget(SpecId.of(id), scope);
            case TASK -> rows.taskTarget(TaskId.of(id), scope);
            case CRITERION -> rows.criterionTarget(CriterionId.of(id), scope);
            case DELIVERABLE, ISSUE_TASK, ISSUE_SPEC, SPEC_TASK, ISSUE_RELATION, CRITERION_LINK, ISSUE_CASE, MILESTONE,
                    ADR, ADR_LINK, VERIFICATION, TEST_CASE, TEST_PLAN, TEST_RUN, TEST_SCOPE, TEST_TAG,
                    RULE, RULE_PROPOSAL, RULE_ACK, ISSUE_RULE_LINK ->
                throw new IllegalStateException("entity() refused it");
        };
        // an issue stays in its project: an edit that names one is refused for that, not for a grant in the other project
        return entity == HistoryEntity.ISSUE || !projectNamed ? edited
                : edited.and(Resolution.of(new Target(ProjectId.of(project), scope)));
    }

    private static HistoryEntity entity(String token) {
        return Tokens.parse("entity", token, EntityEditors.SAVEABLE);
    }

    @Override
    protected Prepared<SaveResult> prepare(SaveCommand c) {
        HistoryEntity entity = entity(c.entity());
        boolean create = c.isCreate();
        String milestone = TextRule.MILESTONE_NAME.optional(c.milestone());
        String milestoneId = MilestoneIds.optional(c.milestoneId());
        if (milestone != null && !create) {
            throw ValidationException.invalid("milestone", ValidationReason.EXISTS_ONLY_FOR, "create");
        }
        if (milestoneId != null && !create) {
            throw ValidationException.invalid(MilestoneIds.FIELD, ValidationReason.EXISTS_ONLY_FOR, "create");
        }
        EntityFields fields = editors.parse(entity, c.fields());
        if (create) {
            fields.requireCreatable();
        } else {
            fields.requireEditable();
            if (fields instanceof IssueFields i && i.projectId().mentioned()) {
                throw new TransitionException(TransitionCode.PROJECT_MOVE_FORBIDDEN, List.of());
            }
        }
        if (entity == HistoryEntity.CRITERION && milestone != null
                && !Objects.equals(milestone, ((CriterionFields) fields).milestone().orNull())) {
            throw ValidationException.invalid("milestone", ValidationReason.MUST_MATCH,
                    String.valueOf(((CriterionFields) fields).milestone().orNull()));
        }
        if (entity == HistoryEntity.CRITERION && milestoneId != null
                && !Objects.equals(milestoneId, ((CriterionFields) fields).milestoneId().orNull())) {
            throw ValidationException.invalid(MilestoneIds.FIELD, ValidationReason.MUST_MATCH,
                    String.valueOf(((CriterionFields) fields).milestoneId().orNull()));
        }
        Map<String, @Nullable String> mentioned = editors.mentioned(fields);
        CanonicalPayload.Fields payloadFields = CanonicalPayload.Fields.empty();
        for (Map.Entry<String, @Nullable String> field : mentioned.entrySet()) {
            String value = field.getValue() == null ? (create ? null : CLEARED) : field.getValue();
            payloadFields = payloadFields.text(field.getKey(), value);
        }
        CanonicalPayload.Fields payload = CanonicalPayload.Fields.empty().text("entity", entity.token())
                .text("id", c.id() == null || c.id().isBlank() ? null : c.id())
                .text("v", Long.toString(c.expectedVersion() == null ? 0 : c.expectedVersion()))
                .with("fields", payloadFields).text("milestone", milestone).text(MilestoneIds.FIELD, milestoneId);
        return new Prepared<>(payload, ctx -> create
                ? create(ctx, entity, fields, c.id(), mentioned, milestone, milestoneId)
                : edit(ctx, entity, fields, c.requireId(), Objects.requireNonNull(c.expectedVersion()), mentioned));
    }

    private SaveResult create(WriteContext ctx, HistoryEntity entity, EntityFields fields, @Nullable String explicitId,
            Map<String, @Nullable String> mentioned, @Nullable String milestone, @Nullable String milestoneId) {
        Instant now = clock.instant();
        Project project = rows.project(Objects.requireNonNull(fields.projectId().orNull()));
        boolean milestoneNamed = milestone != null || milestoneId != null;
        if (ctx.isBatched() || milestoneNamed || fields instanceof CriterionFields) {
            ctx.pinProject(rows, project.id());
        }
        MilestoneService.Milestone milestoneRef = null;
        if (milestoneNamed && entity != HistoryEntity.CRITERION) {
            milestoneRef = milestoneRefs.require(project.id().value(), milestoneId, milestone);
            requireAcceptsWork(milestoneRef.name(), milestoneRef.status());
        }
        MilestoneService.Milestone criterionMs = null;
        // an id the counter issues is held by no record; one that is held is an integrity failure (IssuedIds)
        boolean issued = explicitId == null || explicitId.isBlank();
        String id;
        long version;
        switch (fields) {
            case IssueFields f -> {
                IssueId issueId = issueId(project, explicitId);
                codeRules.checkIssue(null, f.category().orNull(), f.severity().orNull());
                Issue saved = inserted(() -> issues.save(Issue.open(issueId, f, now)), HistoryEntity.ISSUE,
                        project, issueId.value(), issued);
                ctx.markCreatedIssue(saved.id());
                id = saved.id().value();
                version = saved.version();
            }
            case SpecFields f -> {
                SpecId specId = specId(ctx, project, explicitId);
                if (f.parentId().orNull() != null) {
                    ctx.pinProject(rows, project.id());
                }
                validateSpecParent(ctx, specId, project.id(), f.parentId().orNull());
                Spec saved = inserted(() -> specs.save(Spec.create(specId, f, now)), HistoryEntity.SPEC,
                        project, specId.value(), issued);
                ctx.markCreatedSpec(saved.id());
                id = saved.id().value();
                version = saved.version();
            }
            case TaskFields f -> {
                TaskId taskId = taskId(ctx, project, explicitId);
                Task saved = inserted(() -> tasks.save(Task.plan(taskId, f, now)), HistoryEntity.TASK,
                        project, taskId.value(), issued);
                ctx.markCreatedTask(saved.id());
                id = saved.id().value();
                version = saved.version();
            }
            case CriterionFields f -> {
                if (explicitId == null || explicitId.isBlank()) {
                    throw ValidationException.invalid("id", ValidationReason.REQUIRED_FOR_CRITERION);
                }
                CriterionId criterionId = CriterionId.of(explicitId);
                criteria.findByIdKey(criterionId.key()).ifPresent(existing -> {
                    throw taken(ctx, HistoryEntity.CRITERION, existing.projectId(), existing.id().value(), explicitId);
                });
                MilestoneService.Milestone target = milestoneRefs.require(project.id().value(),
                        f.milestoneId().orNull(), f.milestone().orNull());
                requireAcceptsWork(target.name(), target.status());
                if (criteria.findByProjectIdAndMilestoneIdAndCode(project.id(), target.id(),
                        Objects.requireNonNull(f.code().orNull())).isPresent()) {
                    throw duplicate(HistoryEntity.CRITERION, criterionId.value());
                }
                criterionMs = target;
                Criterion saved = inserted(() -> criteria.save(Criterion.open(criterionId, f, target.id())),
                        HistoryEntity.CRITERION, criterionId.value());
                ctx.markCreatedCriterion(saved.id());
                id = saved.id().value();
                version = saved.version();
            }
        }
        if (ctx.session().channel() != Channel.ADMIN) {
            ctx.authorize(gate, List.of(new Target(project.id(), entity.createScope())));
        }
        ChangeSet changes = ChangeSet.empty();
        for (Map.Entry<String, @Nullable String> field : mentioned.entrySet()) {
            if (criterionMs != null && MILESTONE_KEYS.contains(field.getKey())) {
                // the criterion names its milestone by name, by id or both: its history shows both, as they are now
                if (!changes.entries().containsKey("milestone")) {
                    changes = changes.with("milestone", null, criterionMs.name())
                            .with(MilestoneIds.FIELD, null, criterionMs.id());
                }
            } else if (!"".equals(field.getValue())) {
                changes = changes.with(field.getKey(), null, field.getValue());
            }
        }
        if (milestoneRef != null) {
            milestones.linkItem(project.id().value(), entity, id, milestoneRef.id());
            changes = changes.with("milestone", null, milestoneRef.name());
        }
        long historyId = ctx.appendHistory(history, HistoryWriter.Entry.of(entity, id, HistoryOp.CREATE, changes)
                .withProject(project.id().value()));
        return new SaveResult(WriteStatus.COMMITTED, entity.token(), id, version, historyId, ctx.author().value(),
                ctx.login());
    }

    private IssueId issueId(Project project, @Nullable String explicit) {
        if (explicit == null || explicit.isBlank()) {
            return IssueId.of(project.code(), ids.nextIssueNo(project.code()));
        }
        IssueId candidate = IssueId.of(explicit);
        if (!Objects.equals(candidate.projectCode(), project.code())) {
            String prefix = project.code().value() + "-I-";
            throw new ValidationException(ValidationCode.ID_PREFIX_MISMATCH, List.of(explicit, prefix),
                    List.of(new ValidationIssue("id", ValidationReason.MUST_START_WITH, List.of(prefix))), Map.of());
        }
        requireCanonical(explicit, candidate.number(), number -> IssueId.of(project.code(), number).value());
        if (issues.existsById(candidate)) {
            throw duplicate(HistoryEntity.ISSUE, explicit);
        }
        ids.takeIssueNo(project.code(), candidate.number()).ifPresent(next -> {
            throw idAhead(explicit, IssueId.of(project.code(), next).value());
        });
        return candidate;
    }

    private SpecId specId(WriteContext ctx, Project project, @Nullable String explicit) {
        if (explicit == null || explicit.isBlank()) {
            return SpecId.issue(project.code(), ids.nextSpecNo(project.code()));
        }
        SpecId candidate = SpecId.of(explicit);
        if (candidate.number().isPresent() && candidate.numberIn(project.code()).isEmpty()) {
            String prefix = project.code().value() + "-S-";
            throw new ValidationException(ValidationCode.ID_PREFIX_MISMATCH, List.of(explicit, prefix),
                    List.of(new ValidationIssue("id", ValidationReason.MUST_START_WITH, List.of(prefix))), Map.of());
        }
        candidate.numberIn(project.code()).ifPresent(number -> requireCanonical(explicit, number,
                numberOfId -> SpecId.issue(project.code(), numberOfId).value()));
        specs.findByIdKey(candidate.key()).ifPresent(existing -> {
            throw taken(ctx, HistoryEntity.SPEC, existing.projectId(), existing.id().value(), explicit);
        });
        OptionalLong explicitNumber = candidate.numberIn(project.code());
        if (explicitNumber.isPresent()) {
            ids.takeSpecNo(project.code(), explicitNumber.orElseThrow()).ifPresent(next -> {
                throw idAhead(explicit, SpecId.issue(project.code(), next).value());
            });
        }
        return candidate;
    }

    private TaskId taskId(WriteContext ctx, Project project, @Nullable String explicit) {
        if (explicit == null || explicit.isBlank()) {
            return TaskId.issue(project.code(), ids.nextTaskNo(project.code()));
        }
        TaskId candidate = TaskId.of(explicit);
        if (candidate.number().isPresent() && candidate.numberIn(project.code()).isEmpty()) {
            String prefix = project.code().value() + "-T-";
            throw new ValidationException(ValidationCode.ID_PREFIX_MISMATCH, List.of(explicit, prefix),
                    List.of(new ValidationIssue("id", ValidationReason.MUST_START_WITH, List.of(prefix))), Map.of());
        }
        candidate.numberIn(project.code()).ifPresent(number -> requireCanonical(explicit, number,
                numberOfId -> TaskId.issue(project.code(), numberOfId).value()));
        tasks.findByIdKey(candidate.key()).ifPresent(existing -> {
            throw taken(ctx, HistoryEntity.TASK, existing.projectId(), existing.id().value(), explicit);
        });
        OptionalLong explicitNumber = candidate.numberIn(project.code());
        if (explicitNumber.isPresent()) {
            ids.takeTaskNo(project.code(), explicitNumber.orElseThrow()).ifPresent(next -> {
                throw idAhead(explicit, TaskId.issue(project.code(), next).value());
            });
        }
        return candidate;
    }

    private void validateSpecParent(WriteContext ctx, SpecId selfId, ProjectId projectId, @Nullable SpecId parentId) {
        if (parentId == null) {
            return;
        }
        if (Objects.equals(selfId.key(), parentId.key())) {
            throw ValidationException.invalid("parent_id", ValidationReason.MUST_DIFFER_FROM, "id");
        }
        Spec parent = rows.spec(parentId);
        if (!Objects.equals(parent.projectId(), projectId)) {
            throw gate.elsewhere(ctx.session(), new Resolution.Found(parent.projectId(), HistoryEntity.SPEC.token(), parentId.value()),
                    ValidationException.invalid("parent_id", ValidationReason.MUST_MATCH, projectId.value()));
        }
        Set<String> seen = new HashSet<>();
        seen.add(selfId.key());
        Spec cursor = parent;
        while (true) {
            if (!seen.add(cursor.id().key())) {
                throw ValidationException.invalid("parent_id", ValidationReason.MUST_DIFFER_FROM, "id");
            }
            if (cursor.parentId() == null) {
                break;
            }
            Optional<Spec> next = specs.findById(cursor.parentId());
            if (next.isEmpty()) {
                break;
            }
            cursor = next.orElseThrow();
        }
    }

    private record SpecPinResult(ProjectId projectId, boolean pinned) {
    }

    // ceiling: project-level ANSI row lock serializes spec parent/move mutations (lock order: project asc -> spec -> session_grant).
    private SpecPinResult pinSpecHierarchy(SpecId spec, @Nullable ProjectId targetProject) {
        ProjectId current = rows.spec(spec).projectId();
        ProjectId maxPinned;
        if (targetProject != null && !Objects.equals(targetProject, current)) {
            if (LockOrder.PROJECT.compare(current, targetProject) <= 0) {
                rows.pinProject(current);
                rows.pinProject(targetProject);
                maxPinned = targetProject;
            } else {
                rows.pinProject(targetProject);
                rows.pinProject(current);
                maxPinned = current;
            }
        } else {
            rows.pinProject(current);
            maxPinned = current;
        }
        if (rows.pinSpecInProject(spec, current)) {
            return new SpecPinResult(current, true);
        }
        ProjectId movedProject = rows.spec(spec).projectId();
        boolean alreadyPinned = Objects.equals(movedProject, current) || Objects.equals(movedProject, targetProject);
        if (alreadyPinned && rows.pinSpecInProject(spec, movedProject)) {
            return new SpecPinResult(movedProject, true);
        }
        if (!alreadyPinned && LockOrder.PROJECT.compare(movedProject, maxPinned) > 0) {
            rows.pinProject(movedProject);
            if (rows.pinSpecInProject(spec, movedProject)) {
                return new SpecPinResult(movedProject, true);
            }
            movedProject = rows.spec(spec).projectId();
        }
        return new SpecPinResult(movedProject, false);
    }

    private void pinProjectsInOrder(WriteContext ctx, ProjectId first, @Nullable ProjectId second) {
        if (second == null || Objects.equals(first, second)) {
            ctx.pinProject(rows, first);
            return;
        }
        if (LockOrder.PROJECT.compare(first, second) <= 0) {
            ctx.pinProject(rows, first);
            ctx.pinProject(rows, second);
        } else {
            ctx.pinProject(rows, second);
            ctx.pinProject(rows, first);
        }
    }

    /**
     * Pins a task for an edit. An edit that names a project may move the task, and a move deletes the milestone links of the
     * project the task leaves: it pins both projects first (Tier 1, in the order of {@code LockOrder}), so that it waits for a
     * milestone link of either project and a link waits for it, and then the task (Tier 4). Inside a batch the projects were pinned
     * in Phase 1 and are only checked here. Any other edit pins the task alone.
     *
     * @throws ConflictException CONCURRENT_MODIFICATION when the task moved to another project before its pin
     */
    private ProjectId pinTaskForEdit(WriteContext ctx, TaskId id, @Nullable ProjectId targetProject) {
        if (targetProject == null) {
            return ctx.pinTask(rows, id);
        }
        if (ctx.isBatched()) {
            ProjectId currentProject = ctx.pinTask(rows, id);
            ctx.pinProject(rows, currentProject);
            ctx.pinProject(rows, targetProject);
            return currentProject;
        }
        ProjectId currentHint = rows.task(id).projectId();
        pinProjectsInOrder(ctx, currentHint, targetProject);
        ProjectId currentProject = ctx.pinTask(rows, id);
        if (!Objects.equals(currentProject, currentHint)) {
            throw new ConflictException(ConflictCode.CONCURRENT_MODIFICATION,
                    List.of(HistoryEntity.TASK.token(), id.value()));
        }
        return currentProject;
    }

    private static List<Target> moveTargets(ProjectId current, @Nullable ProjectId target, Scope scope) {
        List<Target> targets = new ArrayList<>(2);
        targets.add(new Target(current, scope));
        if (target != null && !Objects.equals(target, current)) {
            targets.add(new Target(target, scope));
        }
        return targets;
    }

    private static void requireCanonical(String explicit, long number, LongFunction<String> canonical) {
        if (number < 1) {
            throw ValidationException.invalid("id", ValidationReason.MUST_BE_POSITIVE);
        }
        String written = canonical.apply(number);
        if (!Objects.equals(written, explicit)) {
            throw ValidationException.invalid("id", ValidationReason.ID_NOT_CANONICAL, written);
        }
    }

    private static ValidationException idAhead(String explicit, String nextId) {
        return new ValidationException(ValidationCode.ID_NUMBER_AHEAD, List.of(explicit, nextId),
                List.of(new ValidationIssue("id", ValidationReason.NUMBER_ABOVE_NEXT, List.of(nextId))), Map.of());
    }

    private SaveResult edit(WriteContext ctx, HistoryEntity entity, EntityFields fields, String id,
            Long expectedVersion, Map<String, @Nullable String> mentioned) {
        Instant now = clock.instant();
        Set<String> diffKeys = new LinkedHashSet<>(mentioned.keySet());
        Map<String, @Nullable String> beforeColumns;
        Map<String, @Nullable String> afterColumns;
        Snapshot before;
        long version;
        ProjectId savedProject;
        MovedOut movedOut = MovedOut.NONE;
        Criterion criterionBefore = null;
        Criterion criterionAfter = null;
        switch (fields) {
            case IssueFields f -> {
                IssueId issueId = IssueId.of(id);
                ctx.requirePinnedIssue(issueId);
                Issue row = rows.issueForWrite(issueId, expectedVersion);
                row.requireNotVerified();
                Issue after = row.edited(f, now);
                if (after.category() == null || after.severity() == null) {
                    codeRules.checkIssue(row, after.category(), after.severity());
                }
                beforeColumns = editors.columns(row);
                afterColumns = editors.columns(after);
                requireChange(mentioned, beforeColumns, afterColumns);
                codeRules.checkIssue(row, after.category(), after.severity());
                before = Snapshot.IssueRow.of(row);
                version = rows.saveIssue(after).version();
                savedProject = row.projectId();
                ctx.authorize(gate, List.of(new Target(row.projectId(), HistoryEntity.ISSUE.updateScope())));
            }
            case SpecFields f -> {
                SpecId specId = SpecId.of(id);
                ProjectId targetProject = f.projectId().orNull();
                boolean hierarchyEdit = f.projectId().mentioned() || f.parentId().mentioned();
                ProjectId currentProject;
                if (ctx.isBatched()) {
                    currentProject = ctx.pinSpec(rows, specId);
                    if (hierarchyEdit) {
                        ctx.pinProject(rows, currentProject);
                        if (targetProject != null) {
                            ctx.pinProject(rows, targetProject);
                        }
                    }
                } else if (hierarchyEdit) {
                    SpecPinResult result = pinSpecHierarchy(specId, targetProject);
                    if (!result.pinned()) {
                        throw new ConflictException(ConflictCode.CONCURRENT_MODIFICATION,
                                List.of(HistoryEntity.SPEC.token(), specId.value()));
                    }
                    currentProject = result.projectId();
                } else {
                    currentProject = rows.pinSpec(specId);
                }
                ctx.authorize(gate, moveTargets(currentProject, targetProject, HistoryEntity.SPEC.updateScope()));
                Spec row = rows.specForWrite(specId, expectedVersion);
                row.requireNotVerified();
                Spec after = row.edited(f, now);
                boolean moved = !Objects.equals(row.projectId(), after.projectId());
                // a completion was decided on the conditions of the project it was reported in, so it does not count in another
                if (moved && (row.id().number().isPresent() || row.status() == SpecStatus.COMPLETED
                        || !specs.findByParentId(row.id()).isEmpty())) {
                    throw new TransitionException(TransitionCode.PROJECT_MOVE_FORBIDDEN, List.of());
                }
                // a specification that names itself is refused by its own rule when it is saved
                if (!Objects.equals(after.id(), after.parentId())) {
                    validateSpecParent(ctx, row.id(), after.projectId(), after.parentId());
                }
                beforeColumns = editors.columns(row);
                afterColumns = editors.columns(after);
                requireChange(mentioned, beforeColumns, afterColumns);
                before = Snapshot.SpecRow.of(row);
                version = rows.saveSpec(after).version();
                if (moved) {
                    movedOut = unlinkMilestones(row.projectId(), HistoryEntity.SPEC, row.id().value());
                }
                savedProject = after.projectId();
            }
            case TaskFields f -> {
                TaskId taskId = TaskId.of(id);
                ProjectId targetProject = f.projectId().orNull();
                ProjectId currentProject = pinTaskForEdit(ctx, taskId, targetProject);
                ctx.authorize(gate, moveTargets(currentProject, targetProject, HistoryEntity.TASK.updateScope()));
                Task row = rows.taskForWrite(taskId, expectedVersion);
                row.requireNotVerified();
                Task after = row.edited(f, now);
                boolean moved = !Objects.equals(row.projectId(), after.projectId());
                // as for a specification: a completion counts only in the project whose conditions it met
                if (moved && (row.id().number().isPresent() || row.state() == TaskState.COMPLETED)) {
                    throw new TransitionException(TransitionCode.PROJECT_MOVE_FORBIDDEN, List.of());
                }
                beforeColumns = editors.columns(row);
                afterColumns = editors.columns(after);
                requireChange(mentioned, beforeColumns, afterColumns);
                before = Snapshot.TaskRow.of(row);
                version = rows.saveTask(after).version();
                if (moved) {
                    movedOut = unlinkMilestones(row.projectId(), HistoryEntity.TASK, row.id().value());
                }
                savedProject = after.projectId();
            }
            case CriterionFields f -> {
                CriterionId criterionId = CriterionId.of(id);
                ProjectId currentHint = rows.criterion(criterionId).projectId();
                if (!ctx.isBatched()) {
                    pinProjectsInOrder(ctx, currentHint, f.projectId().orNull());
                }
                ProjectId currentProject = ctx.pinCriterion(rows, criterionId);
                if (ctx.isBatched()) {
                    ctx.pinProject(rows, currentProject);
                    ProjectId targetProject = f.projectId().orNull();
                    if (targetProject != null) {
                        ctx.pinProject(rows, targetProject);
                    }
                }
                ctx.authorize(gate,
                        moveTargets(currentProject, f.projectId().orNull(), HistoryEntity.CRITERION.updateScope()));
                if (!ctx.isBatched() && !Objects.equals(currentProject, currentHint)) {
                    throw new ConflictException(ConflictCode.CONCURRENT_MODIFICATION,
                            List.of(HistoryEntity.CRITERION.token(), criterionId.value()));
                }
                Criterion row = rows.criterionForWrite(criterionId, expectedVersion);
                row.requireOpenForEdit();
                // the key of the criterion to its milestone keeps the milestone while the criterion exists
                MilestoneRepository.Stored currentMs = milestones.findById(row.projectId().value(), row.milestoneId())
                        .orElseThrow();
                requireAcceptsWork(currentMs.name(), currentMs.status());
                Criterion edited = row.edited(f);
                // the milestone named by the edit, or, for a criterion that moves to another project, the milestone of the
                // same name there; else the milestone it has
                String targetProject = edited.projectId().value();
                MilestoneService.Milestone targetMs = f.milestoneMentioned()
                        ? milestoneRefs.require(targetProject, f.milestoneId().orNull(), f.milestone().orNull())
                        : milestoneRefs.require(targetProject,
                                Objects.equals(row.projectId(), edited.projectId()) ? currentMs.id() : null,
                                currentMs.name());
                requireAcceptsWork(targetMs.name(), targetMs.status());
                Criterion after = edited.withMilestone(targetMs.id());
                beforeColumns = editors.columns(row, currentMs.name());
                afterColumns = editors.columns(after, targetMs.name());
                if (f.milestoneMentioned()) {
                    diffKeys.addAll(MILESTONE_KEYS);
                }
                requireChange(mentioned, beforeColumns, afterColumns);
                if (!Objects.equals(row.projectId(), after.projectId())
                        || !Objects.equals(row.milestoneId(), after.milestoneId())
                        || !Objects.equals(row.code(), after.code())) {
                    criteria.findByProjectIdAndMilestoneIdAndCode(after.projectId(), after.milestoneId(), after.code())
                            .filter(existing -> !Objects.equals(existing.id(), row.id()))
                            .ifPresent(_ -> {
                                throw duplicate(HistoryEntity.CRITERION, after.id().value());
                            });
                }
                before = Snapshot.CriterionRow.of(row, currentMs.name());
                version = rows.saveCriterion(after).version();
                savedProject = after.projectId();
                criterionBefore = row;
                criterionAfter = after;
            }
        }
        ChangeSet changes = ChangeSet.empty();
        for (String key : diffKeys) {
            changes = changes.withIfChanged(key, beforeColumns.get(key), afterColumns.get(key));
        }
        HistoryWriter.Entry edited = HistoryWriter.Entry.of(entity, id, HistoryOp.EDIT, changes).withBefore(before)
                .withProject(savedProject.value());
        if (criterionBefore != null && !Objects.equals(criterionBefore.milestoneId(), criterionAfter.milestoneId())) {
            edited = edited.unlinking(criterionBefore.projectId().value(), entity, id, criterionBefore.milestoneId())
                    .linking(criterionAfter.projectId().value(), entity, id, criterionAfter.milestoneId());
        }
        long historyId = ctx.appendHistory(history, edited);
        for (MilestoneRepository.Stored milestone : movedOut.milestones()) {
            String left = Objects.requireNonNull(movedOut.project()).value();
            ctx.appendHistory(history, HistoryWriter.Entry.of(entity, id, HistoryOp.UNLINK,
                    ChangeSet.empty().with("milestone", milestone.name(), null))
                    .withProject(left).unlinking(left, entity, id, milestone.id()));
        }
        if (movedOut.project() != null) {
            if (entity == HistoryEntity.SPEC) {
                testCaseSpecs.unlinkMoved(ctx, SpecId.of(id));
            } else {
                testScopes.endMoved(ctx, TaskId.of(id));
            }
        }
        return new SaveResult(WriteStatus.COMMITTED, entity.token(), id, version, historyId, ctx.author().value(),
                ctx.login());
    }

    /** The milestones of the project that a moved spec or task left, whose links the move removed. */
    private record MovedOut(@Nullable ProjectId project, List<MilestoneRepository.Stored> milestones) {
        static final MovedOut NONE = new MovedOut(null, List.of());
    }

    /**
     * Removes the milestone links of a spec or task that moves out of {@code project} (a milestone belongs to one project). Each
     * removed link is answered by its milestone, in the order of the names, so that the move records one
     * {@code UNLINK} history row per milestone, in the form of an unlink by {@code op=milestone}.
     */
    private MovedOut unlinkMilestones(ProjectId project, HistoryEntity entity, String id) {
        List<MilestoneRepository.Stored> linked = new ArrayList<>(milestones.milestonesForItem(project.value(), entity, id));
        linked.sort(Comparator.comparing(MilestoneRepository.Stored::name));
        List<MilestoneRepository.Stored> removed = new ArrayList<>(linked.size());
        for (MilestoneRepository.Stored milestone : linked) {
            if (milestones.unlinkItem(project.value(), entity, id, milestone.id())) {
                removed.add(milestone);
            }
        }
        return new MovedOut(project, List.copyOf(removed));
    }

    private static void requireAcceptsWork(String name, MilestoneStatus status) {
        if (!status.acceptsWork()) {
            throw new TransitionException(TransitionCode.MILESTONE_NOT_ACTIVE, List.of(name, status.name()));
        }
    }

    private static void requireChange(Map<String, @Nullable String> mentioned, Map<String, @Nullable String> before,
            Map<String, @Nullable String> after) {
        boolean changed = mentioned.keySet().stream()
                .anyMatch(k -> !Objects.equals(before.get(k), after.get(k)));
        if (!changed) {
            throw new TransitionException(TransitionCode.NOTHING_CHANGES, List.of());
        }
    }

    /** As {@link #inserted(Supplier, HistoryEntity, String)}, or {@link IssuedIds#insert} when the counter issued the id. */
    private static <T> T inserted(Supplier<T> insert, HistoryEntity entity, Project project, String id, boolean issued) {
        return issued ? IssuedIds.insert(insert, entity, project.code(), id) : inserted(insert, entity, id);
    }

    private static <T> T inserted(Supplier<T> insert, HistoryEntity entity, String id) {
        try {
            return insert.get();
        } catch (DuplicateKeyException e) {
            throw new ConflictException(ConflictCode.DUPLICATE_KEY, List.of(entity.token() + " " + id), e);
        }
    }

    /**
     * The refusal of an id that a record of {@code holder} has, in any case of its letters. A session that does not see that
     * project gets back only the id as it wrote it, not how the record writes it.
     */
    private ConflictException taken(WriteContext ctx, HistoryEntity entity, ProjectId holder, String existing,
            String given) {
        return duplicate(entity, gate.sees(ctx.session(), holder) ? existing : given);
    }

    private static ConflictException duplicate(HistoryEntity entity, String id) {
        return new ConflictException(ConflictCode.DUPLICATE_KEY, List.of(entity.token() + " " + id));
    }
}
