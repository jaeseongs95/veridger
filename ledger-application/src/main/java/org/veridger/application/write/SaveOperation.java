// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;
import org.veridger.application.admin.MilestoneService;
import org.veridger.application.gate.Resolution;
import org.veridger.application.gate.Target;
import org.veridger.application.history.ChangeSet;
import org.veridger.application.history.HistoryWriter;
import org.veridger.application.history.Snapshot;
import org.veridger.application.write.WriteResult.SaveResult;
import org.veridger.database.repository.IssueRepository;
import org.veridger.database.repository.SpecRepository;
import org.veridger.database.repository.TaskRepository;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.ConflictException;
import org.veridger.domain.error.ErrorPhrase;
import org.veridger.domain.error.TransitionCode;
import org.veridger.domain.error.TransitionException;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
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
import org.veridger.domain.rule.Scope;
import org.veridger.domain.rule.SpecStatus;
import org.veridger.domain.rule.TaskState;
import org.veridger.domain.value.CanonicalPayload;
import org.veridger.domain.value.IssueId;
import org.veridger.domain.value.MilestoneIds;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.SpecId;
import org.veridger.domain.value.TaskId;
import org.veridger.domain.value.TextRule;
import org.veridger.domain.value.Tokens;
import org.veridger.domain.value.VisibleText;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Component;

/** Creates (expected version 0) or edits an issue, specification, or task. */
@Component
public class SaveOperation extends WriteOperation<SaveCommand, SaveResult> {

    private static final String CLEARED = "\u0000";
    private final EntityEditors editors;
    private final CodeRules codeRules;
    private final IssueRepository issues;
    private final SpecRepository specs;
    private final TaskRepository tasks;
    private final NewItemIds newIds;
    private final ItemMilestones itemMilestones;
    private final ItemChecks itemChecks;

    /** The text whose items test cases check, before and after an edit. */
    private record ItemTexts(@Nullable String before, @Nullable String after) {
    }

    SaveOperation(WriteTools tools, EntityEditors editors, CodeRules codeRules, IssueRepository issues,
            SpecRepository specs, TaskRepository tasks, NewItemIds newIds, ItemMilestones itemMilestones,
            ItemChecks itemChecks) {
        super(tools, ReceiptOperation.SAVE, SaveResult.class);
        this.editors = editors;
        this.codeRules = codeRules;
        this.issues = issues;
        this.specs = specs;
        this.tasks = tasks;
        this.newIds = newIds;
        this.itemMilestones = itemMilestones;
        this.itemChecks = itemChecks;
    }

    @Override
    protected Resolution resolve(SaveCommand c) {
        HistoryEntity entity = entity(c.entity());
        String project = c.mentionedProject();
        boolean projectNamed = !VisibleText.isBlank("project_id", project);
        if (c.isCreate()) {
            if (!projectNamed) {
                throw ValidationException.invalid("project_id", ValidationReason.REQUIRED);
            }
            return Resolution.of(new Target(ProjectId.of(project), entity.createScope()));
        }
        String id = c.requireId();
        Scope scope = entity.updateScope();
        Resolution edited = switch (entity) {
            case ISSUE -> rows().issueTarget(IssueId.of(id), scope);
            case SPEC -> rows().specTarget(SpecId.of(id), scope);
            case TASK -> rows().taskTarget(TaskId.of(id), scope);
            case DELIVERABLE, ISSUE_TASK, ISSUE_SPEC, SPEC_TASK, ISSUE_RELATION, CRITERION, CRITERION_LINK, ISSUE_CASE, MILESTONE,
                    ADR, ADR_LINK, VERIFICATION, TEST_CASE, TEST_PLAN, TEST_RUN, TEST_SCOPE, TEST_TAG,
                    RULE, RULE_PROPOSAL, RULE_ACK, ISSUE_RULE_LINK, PURPOSE ->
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
            throw ValidationException.invalid("milestone", ValidationReason.EXISTS_ONLY_FOR, ErrorPhrase.ACTION_CREATE.text());
        }
        if (milestoneId != null && !create) {
            throw ValidationException.invalid(MilestoneIds.FIELD, ValidationReason.EXISTS_ONLY_FOR,
                    ErrorPhrase.ACTION_CREATE.text());
        }
        EntityFields fields = editors.parse(entity, c.fields());
        if (create) {
            fields.requireCreatable();
        } else {
            fields.requireEditable();
        }
        Map<String, @Nullable String> mentioned = editors.mentioned(fields);
        CanonicalPayload.Fields payloadFields = CanonicalPayload.Fields.empty();
        for (Map.Entry<String, @Nullable String> field : mentioned.entrySet()) {
            String value = field.getValue() == null ? (create ? null : CLEARED) : field.getValue();
            payloadFields = payloadFields.text(field.getKey(), value);
        }
        CanonicalPayload.Fields payload = CanonicalPayload.Fields.empty().text("entity", entity.token())
                .text("id", c.explicitId())
                .text("v", Long.toString(c.expectedVersion() == null ? 0 : c.expectedVersion()))
                .with("fields", payloadFields).text("milestone", milestone).text(MilestoneIds.FIELD, milestoneId);
        return new Prepared<>(payload, ctx -> create
                ? create(ctx, entity, fields, c.explicitId(), mentioned, milestone, milestoneId)
                : edit(ctx, entity, fields, c.requireId(), Objects.requireNonNull(c.expectedVersion()), mentioned));
    }

    private SaveResult create(WriteContext ctx, HistoryEntity entity, EntityFields fields, @Nullable String explicitId,
            Map<String, @Nullable String> mentioned, @Nullable String milestone, @Nullable String milestoneId) {
        Instant now = now();
        Project project = rows().project(Objects.requireNonNull(fields.projectId().orNull()));
        boolean milestoneNamed = milestone != null || milestoneId != null;
        if (ctx.isBatched() || milestoneNamed) {
            ctx.pinProject(rows(), project.id());
        }
        MilestoneService.Milestone milestoneRef = null;
        if (milestoneNamed) {
            milestoneRef = itemMilestones.requireOpen(project.id().value(), milestoneId, milestone);
        }
        // an id the counter issues is held by no record; one that is held is an integrity failure (IssuedIds)
        boolean issued = explicitId == null;
        String id;
        long version;
        switch (fields) {
            case IssueFields f -> {
                IssueId issueId = newIds.issue(project, explicitId);
                codeRules.checkIssue(ctx, null, f.category().orNull(), f.severity().orNull());
                Issue saved = inserted(() -> issues.save(Issue.open(issueId, f, now)), HistoryEntity.ISSUE,
                        project, issueId.value(), issued);
                ctx.markCreatedIssue(saved.id());
                id = saved.id().value();
                version = saved.version();
            }
            case SpecFields f -> {
                SpecId specId = newIds.spec(ctx, project, explicitId);
                if (f.parentId().orNull() != null) {
                    ctx.pinProject(rows(), project.id());
                }
                validateSpecParent(ctx, specId, project.id(), f.parentId().orNull());
                ItemChecks.requireDistinct("acceptance_criteria", f.acceptanceCriteria().orNull());
                Spec saved = inserted(() -> specs.save(Spec.create(specId, f, now)), HistoryEntity.SPEC,
                        project, specId.value(), issued);
                ctx.markCreatedSpec(saved.id());
                id = saved.id().value();
                version = saved.version();
            }
            case TaskFields f -> {
                TaskId taskId = newIds.task(ctx, project, explicitId);
                ItemChecks.requireDistinct("success_condition", f.successCondition().orNull());
                Task saved = inserted(() -> tasks.save(Task.plan(taskId, f, now)), HistoryEntity.TASK,
                        project, taskId.value(), issued);
                ctx.markCreatedTask(saved.id());
                id = saved.id().value();
                version = saved.version();
            }
        }
        if (ctx.session().channel() != Channel.ADMIN) {
            authorize(ctx, List.of(new Target(project.id(), entity.createScope())));
        }
        ChangeSet changes = ChangeSet.empty();
        for (Map.Entry<String, @Nullable String> field : mentioned.entrySet()) {
            if (!"".equals(field.getValue())) {
                changes = changes.with(field.getKey(), null, field.getValue());
            }
        }
        if (milestoneRef != null) {
            itemMilestones.link(project.id().value(), entity, id, milestoneRef.id());
            changes = changes.with("milestone", null, milestoneRef.name());
        }
        long historyId = append(ctx, HistoryWriter.Entry.of(entity, id, HistoryOp.CREATE, changes)
                .withProject(project.id().value()));
        return new SaveResult(WriteStatus.COMMITTED, entity.token(), id, version, historyId, ctx.author().value(),
                ctx.login());
    }

    private void validateSpecParent(WriteContext ctx, SpecId selfId, ProjectId projectId, @Nullable SpecId parentId) {
        if (parentId == null) {
            return;
        }
        if (Objects.equals(selfId.key(), parentId.key())) {
            throw ValidationException.invalid("parent_id", ValidationReason.MUST_NOT_BE_THE_SPEC_ITSELF);
        }
        Spec parent = rows().spec(parentId);
        if (!Objects.equals(parent.projectId(), projectId)) {
            throw gate().elsewhere(ctx.session(), new Resolution.Found(parent.projectId(), HistoryEntity.SPEC.token(), parentId.value()),
                    ValidationException.invalid("parent_id", ValidationReason.MUST_MATCH, projectId.value()));
        }
        Set<String> seen = new HashSet<>();
        seen.add(selfId.key());
        Spec cursor = parent;
        while (true) {
            if (!seen.add(cursor.id().key())) {
                throw ValidationException.invalid("parent_id", ValidationReason.PARENT_CHAIN_LOOPS);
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
        ProjectId current = rows().spec(spec).projectId();
        ProjectId maxPinned;
        if (targetProject != null && !Objects.equals(targetProject, current)) {
            if (LockOrder.PROJECT.compare(current, targetProject) <= 0) {
                rows().pinProject(current);
                rows().pinProject(targetProject);
                maxPinned = targetProject;
            } else {
                rows().pinProject(targetProject);
                rows().pinProject(current);
                maxPinned = current;
            }
        } else {
            rows().pinProject(current);
            maxPinned = current;
        }
        if (rows().pinSpecInProject(spec, current)) {
            return new SpecPinResult(current, true);
        }
        ProjectId movedProject = rows().spec(spec).projectId();
        boolean alreadyPinned = Objects.equals(movedProject, current) || Objects.equals(movedProject, targetProject);
        if (alreadyPinned && rows().pinSpecInProject(spec, movedProject)) {
            return new SpecPinResult(movedProject, true);
        }
        if (!alreadyPinned && LockOrder.PROJECT.compare(movedProject, maxPinned) > 0) {
            rows().pinProject(movedProject);
            if (rows().pinSpecInProject(spec, movedProject)) {
                return new SpecPinResult(movedProject, true);
            }
            movedProject = rows().spec(spec).projectId();
        }
        return new SpecPinResult(movedProject, false);
    }

    private void pinProjectsInOrder(WriteContext ctx, ProjectId first, @Nullable ProjectId second) {
        if (second == null || Objects.equals(first, second)) {
            ctx.pinProject(rows(), first);
            return;
        }
        if (LockOrder.PROJECT.compare(first, second) <= 0) {
            ctx.pinProject(rows(), first);
            ctx.pinProject(rows(), second);
        } else {
            ctx.pinProject(rows(), second);
            ctx.pinProject(rows(), first);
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
            return ctx.pinTask(rows(), id);
        }
        if (ctx.isBatched()) {
            ProjectId currentProject = ctx.pinTask(rows(), id);
            ctx.pinProject(rows(), currentProject);
            ctx.pinProject(rows(), targetProject);
            return currentProject;
        }
        ProjectId currentHint = rows().task(id).projectId();
        pinProjectsInOrder(ctx, currentHint, targetProject);
        ProjectId currentProject = ctx.pinTask(rows(), id);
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

    private SaveResult edit(WriteContext ctx, HistoryEntity entity, EntityFields fields, String id,
            Long expectedVersion, Map<String, @Nullable String> mentioned) {
        Instant now = now();
        Map<String, @Nullable String> beforeColumns;
        Map<String, @Nullable String> afterColumns;
        Snapshot before;
        long version;
        ProjectId savedProject;
        ProjectId left = null;
        // an issue has no items
        ItemTexts itemTexts = null;
        switch (fields) {
            case IssueFields f -> {
                IssueId issueId = IssueId.of(id);
                ctx.requirePinnedIssue(issueId);
                Issue row = rows().issueForWrite(issueId, expectedVersion);
                // an issue stays in its project: naming that project again is no move
                if (f.projectId().mentioned() && !Objects.equals(row.projectId(), f.projectId().orNull())) {
                    throw new TransitionException(TransitionCode.PROJECT_MOVE_FORBIDDEN, List.of());
                }
                row.requireNotVerified();
                Issue after = row.edited(f, now);
                if (after.category() == null || after.severity() == null) {
                    codeRules.checkIssue(ctx, row, after.category(), after.severity());
                }
                beforeColumns = editors.columns(row);
                afterColumns = editors.columns(after);
                requireChange(mentioned, beforeColumns, afterColumns);
                codeRules.checkIssue(ctx, row, after.category(), after.severity());
                before = Snapshot.IssueRow.of(row);
                version = rows().saveIssue(after).version();
                savedProject = row.projectId();
                authorize(ctx, List.of(new Target(row.projectId(), HistoryEntity.ISSUE.updateScope())));
            }
            case SpecFields f -> {
                SpecId specId = SpecId.of(id);
                ProjectId targetProject = f.projectId().orNull();
                boolean hierarchyEdit = f.projectId().mentioned() || f.parentId().mentioned();
                ProjectId currentProject;
                if (ctx.isBatched()) {
                    currentProject = ctx.pinSpec(rows(), specId);
                    if (hierarchyEdit) {
                        ctx.pinProject(rows(), currentProject);
                        if (targetProject != null) {
                            ctx.pinProject(rows(), targetProject);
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
                    currentProject = rows().pinSpec(specId);
                }
                authorize(ctx, moveTargets(currentProject, targetProject, HistoryEntity.SPEC.updateScope()));
                Spec row = rows().specForWrite(specId, expectedVersion);
                row.requireNotVerified();
                Spec after = row.edited(f, now);
                ItemChecks.requireDistinct("acceptance_criteria", after.acceptanceCriteria());
                itemTexts = new ItemTexts(row.acceptanceCriteria(), after.acceptanceCriteria());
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
                version = rows().saveSpec(after).version();
                if (moved) {
                    left = row.projectId();
                }
                savedProject = after.projectId();
            }
            case TaskFields f -> {
                TaskId taskId = TaskId.of(id);
                ProjectId targetProject = f.projectId().orNull();
                ProjectId currentProject = pinTaskForEdit(ctx, taskId, targetProject);
                authorize(ctx, moveTargets(currentProject, targetProject, HistoryEntity.TASK.updateScope()));
                Task row = rows().taskForWrite(taskId, expectedVersion);
                row.requireNotVerified();
                Task after = row.edited(f, now);
                ItemChecks.requireDistinct("success_condition", after.successCondition());
                itemTexts = new ItemTexts(row.successCondition(), after.successCondition());
                boolean moved = !Objects.equals(row.projectId(), after.projectId());
                // as for a specification: a completion counts only in the project whose conditions it met
                if (moved && (row.id().number().isPresent() || row.state() == TaskState.COMPLETED)) {
                    throw new TransitionException(TransitionCode.PROJECT_MOVE_FORBIDDEN, List.of());
                }
                beforeColumns = editors.columns(row);
                afterColumns = editors.columns(after);
                requireChange(mentioned, beforeColumns, afterColumns);
                before = Snapshot.TaskRow.of(row);
                version = rows().saveTask(after).version();
                if (moved) {
                    left = row.projectId();
                }
                savedProject = after.projectId();
            }
        }
        ChangeSet changes = ChangeSet.empty();
        for (String key : mentioned.keySet()) {
            changes = changes.withIfChanged(key, beforeColumns.get(key), afterColumns.get(key));
        }
        HistoryWriter.Entry edited = HistoryWriter.Entry.of(entity, id, HistoryOp.EDIT, changes).withBefore(before)
                .withProject(savedProject.value());
        long historyId = append(ctx, edited);
        if (itemTexts != null && !Objects.equals(itemTexts.before(), itemTexts.after())) {
            itemChecks.saved(ctx, entity, id, savedProject.value(), itemTexts.before(), itemTexts.after(), historyId);
        }
        if (left != null) {
            itemMilestones.leave(ctx, left, entity, id);
            itemChecks.left(ctx, entity, id);
        }
        return new SaveResult(WriteStatus.COMMITTED, entity.token(), id, version, historyId, ctx.author().value(),
                ctx.login());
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
            // A specification or task id that was free a moment ago was taken by another request, maybe in a project that the
            // session may not read: the request is sent again, and NewItemIds then answers by what the session may read. An
            // issue id that a caller chooses is of the project of the create.
            ConflictCode code = entity == HistoryEntity.ISSUE ? ConflictCode.DUPLICATE_KEY
                    : ConflictCode.CONCURRENT_MODIFICATION;
            throw new ConflictException(code, List.of(entity.token(), id), e);
        }
    }


}
