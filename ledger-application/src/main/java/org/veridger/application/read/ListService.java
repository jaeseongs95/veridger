// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.read;

import java.time.Instant;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.veridger.database.repository.CriterionQueryRepository;
import org.veridger.database.repository.DateQuery;
import org.veridger.database.repository.EntityLookupRepository;
import org.veridger.database.repository.IssueQueryRepository;
import org.veridger.database.repository.IssueSummary;
import org.veridger.database.repository.MilestoneRepository;
import org.veridger.database.repository.SpecQueryRepository;
import org.veridger.database.repository.SpecSummary;
import org.veridger.database.repository.TaskQueryRepository;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.rule.AttentionKind;
import org.veridger.domain.rule.CriterionState;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.IssueStatus;
import org.veridger.domain.rule.SpecStatus;
import org.veridger.domain.rule.TaskState;
import org.veridger.domain.value.CodeValue;
import org.veridger.domain.value.CriterionId;
import org.veridger.domain.value.IssueId;
import org.veridger.domain.value.MaxRows;
import org.veridger.domain.value.MilestoneIds;
import org.veridger.domain.value.PageCursor;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.SpecId;
import org.veridger.domain.value.TaskId;
import org.veridger.domain.value.TextRule;
import org.veridger.domain.value.Tokens;
import org.veridger.domain.value.UtcInstant;

/**
 * Project-scoped keyset lists of issues, specifications, tasks, and milestone criteria.
 */
@Service
@Transactional(readOnly = true)
public class ListService {

    public record IssuesQuery(@Nullable String project, @Nullable String status, @Nullable String severity,
            @Nullable String category, @Nullable String createdFrom, @Nullable String createdTo,
            @Nullable String owner, @Nullable String attention, @Nullable String taskId, @Nullable String order,
            @Nullable Number maxRows, @Nullable String cursor, @Nullable String milestone,
            @Nullable String milestoneId) {

        public IssuesQuery(@Nullable String project, @Nullable String status, @Nullable String severity,
                @Nullable String category, @Nullable String createdFrom, @Nullable String createdTo,
                @Nullable String owner, @Nullable String attention, @Nullable String taskId, @Nullable String order,
                @Nullable Number maxRows, @Nullable String cursor, @Nullable String milestone) {
            this(project, status, severity, category, createdFrom, createdTo, owner, attention, taskId, order,
                    maxRows, cursor, milestone, null);
        }

        public IssuesQuery(@Nullable String project, @Nullable String status, @Nullable String severity,
                @Nullable String category, @Nullable String createdFrom, @Nullable String createdTo,
                @Nullable String owner, @Nullable String attention, @Nullable String taskId, @Nullable String order,
                @Nullable Number maxRows, @Nullable String cursor) {
            this(project, status, severity, category, createdFrom, createdTo, owner, attention, taskId, order,
                    maxRows, cursor, null);
        }

        public IssuesQuery(@Nullable String project, @Nullable String status, @Nullable String severity,
                @Nullable String category, @Nullable String createdFrom, @Nullable String createdTo,
                @Nullable String owner, @Nullable String attention, @Nullable String order, @Nullable Number maxRows,
                @Nullable String cursor) {
            this(project, status, severity, category, createdFrom, createdTo, owner, attention, null, order, maxRows,
                    cursor);
        }

        public IssuesQuery(@Nullable String project, @Nullable String status, @Nullable String severity,
                @Nullable String category, @Nullable String owner, @Nullable String attention,
                @Nullable Number maxRows, @Nullable String cursor) {
            this(project, status, severity, category, null, null, owner, attention, null, null, maxRows, cursor);
        }

        public IssuesQuery {
            project = Texts.nullIfBlank(project);
            status = Texts.nullIfBlank(status);
            severity = Texts.nullIfBlank(severity);
            category = Texts.nullIfBlank(category);
            createdFrom = Texts.nullIfBlank(createdFrom);
            createdTo = Texts.nullIfBlank(createdTo);
            owner = Texts.nullIfBlank(owner);
            attention = Texts.nullIfBlank(attention);
            taskId = Texts.nullIfBlank(taskId);
            order = Texts.nullIfBlank(order);
            milestone = TextRule.MILESTONE_NAME.optional(milestone);
            milestoneId = MilestoneIds.optional(milestoneId);
        }
    }

    public record SpecsQuery(@Nullable String project, @Nullable String status, @Nullable String parentId,
            @Nullable String priority, @Nullable String owner, @Nullable String attention, @Nullable Number maxRows,
            @Nullable String cursor, @Nullable String milestone, @Nullable String milestoneId) {

        public SpecsQuery(@Nullable String project, @Nullable String status, @Nullable String parentId,
                @Nullable String priority, @Nullable String owner, @Nullable String attention,
                @Nullable Number maxRows, @Nullable String cursor, @Nullable String milestone) {
            this(project, status, parentId, priority, owner, attention, maxRows, cursor, milestone, null);
        }

        public SpecsQuery(@Nullable String project, @Nullable String status, @Nullable String parentId,
                @Nullable String priority, @Nullable String owner, @Nullable String attention,
                @Nullable Number maxRows, @Nullable String cursor) {
            this(project, status, parentId, priority, owner, attention, maxRows, cursor, null);
        }

        public SpecsQuery {
            project = Texts.nullIfBlank(project);
            status = Texts.nullIfBlank(status);
            parentId = Texts.nullIfBlank(parentId);
            priority = Texts.nullIfBlank(priority);
            owner = Texts.nullIfBlank(owner);
            attention = Texts.nullIfBlank(attention);
            milestone = TextRule.MILESTONE_NAME.optional(milestone);
            milestoneId = MilestoneIds.optional(milestoneId);
        }
    }

    public record TasksQuery(@Nullable String project, @Nullable String state, @Nullable String owner,
            @Nullable String attention, @Nullable Number maxRows, @Nullable String cursor, @Nullable String milestone,
            @Nullable String milestoneId) {

        public TasksQuery(@Nullable String project, @Nullable String state, @Nullable String owner,
                @Nullable String attention, @Nullable Number maxRows, @Nullable String cursor,
                @Nullable String milestone) {
            this(project, state, owner, attention, maxRows, cursor, milestone, null);
        }

        public TasksQuery(@Nullable String project, @Nullable String state, @Nullable String owner,
                @Nullable String attention, @Nullable Number maxRows, @Nullable String cursor) {
            this(project, state, owner, attention, maxRows, cursor, null);
        }

        public TasksQuery {
            project = Texts.nullIfBlank(project);
            state = Texts.nullIfBlank(state);
            owner = Texts.nullIfBlank(owner);
            attention = Texts.nullIfBlank(attention);
            milestone = TextRule.MILESTONE_NAME.optional(milestone);
            milestoneId = MilestoneIds.optional(milestoneId);
        }
    }

    public record CriteriaQuery(@Nullable String project, @Nullable String state, @Nullable String milestone,
            @Nullable Number maxRows, @Nullable String cursor, boolean archived, @Nullable String milestoneId) {

        public CriteriaQuery(@Nullable String project, @Nullable String state, @Nullable String milestone,
                @Nullable Number maxRows, @Nullable String cursor, boolean archived) {
            this(project, state, milestone, maxRows, cursor, archived, null);
        }

        public CriteriaQuery(@Nullable String project, @Nullable String state, @Nullable String milestone,
                @Nullable Number maxRows, @Nullable String cursor) {
            this(project, state, milestone, maxRows, cursor, false);
        }

        public CriteriaQuery {
            project = Texts.nullIfBlank(project);
            state = Texts.nullIfBlank(state);
            milestone = TextRule.MILESTONE_NAME.optional(milestone);
            milestoneId = MilestoneIds.optional(milestoneId);
        }
    }

    public record IssueItem(String id, String title, String category, String severity, String status,
            @Nullable String mergedInto, @Nullable String owner, long version, Instant createdAt, Instant updatedAt,
            List<String> milestones) {
    }

    public record SpecItem(String id, @Nullable String parentId, String title, String status,
            @Nullable String priority, @Nullable String ownerActorId, long version, Instant createdAt,
            Instant updatedAt, List<String> milestones) {
    }

    public record TaskItem(String id, String title, String state, @Nullable String ownerActorId, long version,
            Instant createdAt, Instant updatedAt, List<String> milestones) {
    }

    public record CriterionItem(String id, @Nullable String milestone, String milestoneId, @Nullable String goalLabel,
            @Nullable String code, String criterionText, String state, long version, @Nullable Instant createdAt,
            @Nullable Instant updatedAt) {
    }

    /** Per-milestone criterion readiness summary. */
    public record MilestoneRollup(String milestone, long total, long met, long completed, long active, long planned,
            long notMet, long unknown, @Nullable String milestoneId) {

        public MilestoneRollup(String milestone, long total, long met, long completed, long active, long planned,
                long notMet, long unknown) {
            this(milestone, total, met, completed, active, planned, notMet, unknown, null);
        }

        public int metPercent() {
            return total <= 0L ? 0 : (int) Math.round((met * 100.0) / total);
        }
    }

    /** Linked work item counts for one milestone criterion. */
    public record CriterionLinkCounts(long issues, long specs, long tasks) {
        public static final CriterionLinkCounts ZERO = new CriterionLinkCounts(0L, 0L, 0L);

        public long total() {
            return issues + specs + tasks;
        }
    }

    private static final int MAX_OWNER_CHARS = 200;

    private final IssueQueryRepository issues;
    private final SpecQueryRepository specs;
    private final TaskQueryRepository tasks;
    private final CriterionQueryRepository criteria;
    private final Cursors cursors;
    private final MilestoneRepository milestones;
    private final EntityLookupRepository entityLookup;

    public ListService(IssueQueryRepository issues, SpecQueryRepository specs, TaskQueryRepository tasks,
            CriterionQueryRepository criteria, Cursors cursors, MilestoneRepository milestones,
            EntityLookupRepository entityLookup) {
        this.issues = issues;
        this.specs = specs;
        this.tasks = tasks;
        this.criteria = criteria;
        this.cursors = cursors;
        this.milestones = milestones;
        this.entityLookup = entityLookup;
    }

    public Page<IssueItem> issues(IssuesQuery q) {
        return issues(q, DateRange.NONE, false, null);
    }

    public Page<IssueItem> issues(IssuesQuery q, @Nullable Set<ProjectId> allowedProjects) {
        return issues(q, DateRange.NONE, false, allowedProjects);
    }

    public Page<IssueItem> issues(IssuesQuery q, DateRange range) {
        return issues(q, range, false, null);
    }

    public Page<IssueItem> issues(IssuesQuery q, DateRange range, boolean countMatches) {
        return issues(q, range, countMatches, null);
    }

    public Page<IssueItem> issues(IssuesQuery q, DateRange range, boolean countMatches,
            @Nullable Set<ProjectId> allowedProjects) {
        DateQuery dates = range.query();
        ProjectId project = requireProject(q.project());
        IssueStatus status = q.status() == null ? null : Tokens.parseName("status", q.status(), IssueStatus.values());
        CodeValue severity = q.severity() == null ? null : CodeValue.of(q.severity());
        CodeValue category = q.category() == null ? null : CodeValue.of(q.category());
        Instant from = q.createdFrom() == null ? null : UtcInstant.parse("created_from", q.createdFrom()).value();
        Instant to = q.createdTo() == null ? null : UtcInstant.parse("created_to", q.createdTo()).value();
        String owner = checkOwner(q.owner());
        AttentionKind attention = parseAttention(q.attention(), HistoryEntity.ISSUE);
        TaskId taskId = q.taskId() == null ? null : TaskId.of(q.taskId());
        IssueQueryRepository.Order order = q.order() == null ? IssueQueryRepository.Order.NEWEST_FIRST
                : Tokens.parseName("order", q.order(), IssueQueryRepository.Order.values());
        MaxRows maxRows = cursors.maxRows(q.maxRows());
        IssueQueryRepository.Filter filter = new IssueQueryRepository.Filter(status, severity, category, from, to,
                owner, attention, taskId);
        List<String> key = !MilestoneFilters.named(q.milestoneId(), q.milestone())
                ? List.of(project.value(), filter.toString(), order.name())
                : List.of(project.value(), filter.toString(), order.name(),
                        MilestoneFilters.cursorKey(q.milestoneId(), q.milestone()));
        Object criteriaKey = dates.cursorCriteria(key);
        var after = cursors.decode(q.cursor(), PageCursor.Kind.ISSUES, criteriaKey)
                .map(ListService::issuePosition);
        // the cursor is checked first, as in every list; then a milestone the project does not have is NOT_FOUND
        String milestoneId = MilestoneFilters.resolve(milestones, project, q.milestoneId(), q.milestone());
        if (taskId != null && allowedProjects != null && !isTaskAllowed(taskId, allowedProjects)) {
            Page<IssueItem> empty = new Page<>(List.of(), false, null);
            return countMatches ? empty.withMatchingCount(0L) : empty;
        }
        var page = after.map(position -> issues.page(project, filter, maxRows, order, dates, position, milestoneId))
                .orElseGet(() -> issues.page(project, filter, maxRows, order, dates, null, milestoneId));
        Map<String, List<String>> related = milestones.namesForItems(project.value(), HistoryEntity.ISSUE,
                page.rows().stream().map(row -> row.id().value()).toList());
        Set<String> allowedMergedTargets = allowedMergedTargets(page.rows(), allowedProjects);
        var result = cursors.page(page, PageCursor.Kind.ISSUES, criteriaKey,
                r -> toIssueItem(r, related.getOrDefault(r.id().value(), List.of()), allowedMergedTargets),
                r -> Objects.requireNonNull(dates.sortKey(r.createdAt(), r.updatedAt()), "sortKey").toString(),
                r -> r.id().value());
        if (!countMatches) {
            return result;
        }
        long total = after.isEmpty() && !page.truncated() ? page.rows().size()
                : issues.count(project, filter, dates, milestoneId);
        return result.withMatchingCount(total);
    }

    public Page<SpecItem> specs(SpecsQuery q) {
        return specs(q, DateRange.NONE);
    }

    public Page<SpecItem> specs(SpecsQuery q, DateRange range) {
        return specs(q, range, false);
    }

    public Page<SpecItem> specs(SpecsQuery q, DateRange range, boolean countMatches) {
        DateQuery dates = range.query();
        ProjectId project = requireProject(q.project());
        SpecStatus status = q.status() == null ? null : Tokens.parseName("status", q.status(), SpecStatus.values());
        SpecId parentId = q.parentId() == null ? null : SpecId.of(q.parentId());
        String priority = q.priority() == null ? null : TextRule.PRIORITY.required(q.priority());
        String owner = checkOwner(q.owner());
        AttentionKind attention = parseAttention(q.attention(), HistoryEntity.SPEC);
        MaxRows maxRows = cursors.maxRows(q.maxRows());
        SpecQueryRepository.Filter filter = new SpecQueryRepository.Filter(status, parentId, priority, owner,
                attention);
        Object criteriaKey = dates.cursorCriteria(milestoneKey(project, filter, q.milestoneId(), q.milestone()));
        var after = cursors.decode(q.cursor(), PageCursor.Kind.SPECS, criteriaKey).map(ListService::specPosition);
        String milestoneId = MilestoneFilters.resolve(milestones, project, q.milestoneId(), q.milestone());
        var page = after.map(position -> specs.page(project, filter, maxRows, dates, position, milestoneId))
                .orElseGet(() -> specs.page(project, filter, maxRows, dates, null, milestoneId));
        Map<String, List<String>> related = milestones.namesForItems(project.value(), HistoryEntity.SPEC,
                page.rows().stream().map(row -> row.id().value()).toList());
        var result = cursors.page(page, PageCursor.Kind.SPECS, criteriaKey,
                r -> toSpecItem(r, related.getOrDefault(r.id().value(), List.of())),
                r -> Objects.requireNonNull(dates.sortKey(r.createdAt(), r.updatedAt()), "sortKey").toString(),
                r -> r.id().value());
        if (!countMatches) {
            return result;
        }
        long total = after.isEmpty() && !page.truncated() ? page.rows().size()
                : specs.count(project, filter, dates, milestoneId);
        return result.withMatchingCount(total);
    }

    public Page<TaskItem> tasks(TasksQuery q) {
        return tasks(q, DateRange.NONE);
    }

    public Page<TaskItem> tasks(TasksQuery q, DateRange range) {
        return tasks(q, range, false);
    }

    public Page<TaskItem> tasks(TasksQuery q, DateRange range, boolean countMatches) {
        DateQuery dates = range.query();
        ProjectId project = requireProject(q.project());
        TaskState state = q.state() == null ? null : Tokens.parseName("state", q.state(), TaskState.values());
        String owner = checkOwner(q.owner());
        AttentionKind attention = parseAttention(q.attention(), HistoryEntity.TASK);
        MaxRows maxRows = cursors.maxRows(q.maxRows());
        TaskQueryRepository.Filter filter = new TaskQueryRepository.Filter(state, owner, attention);
        Object criteriaKey = dates.cursorCriteria(milestoneKey(project, filter, q.milestoneId(), q.milestone()));
        var after = cursors.decode(q.cursor(), PageCursor.Kind.TASKS, criteriaKey).map(ListService::taskPosition);
        String milestoneId = MilestoneFilters.resolve(milestones, project, q.milestoneId(), q.milestone());
        var page = after.map(position -> tasks.page(project, filter, maxRows, dates, position, milestoneId))
                .orElseGet(() -> tasks.page(project, filter, maxRows, dates, null, milestoneId));
        Map<String, List<String>> related = milestones.namesForItems(project.value(), HistoryEntity.TASK,
                page.rows().stream().map(row -> row.id().value()).toList());
        var result = cursors.page(page, PageCursor.Kind.TASKS, criteriaKey,
                r -> new TaskItem(r.id().value(), r.title(), r.state().name(), r.ownerActorId(), r.version(),
                        r.createdAt(), r.updatedAt(), related.getOrDefault(r.id().value(), List.of())),
                r -> Objects.requireNonNull(dates.sortKey(r.createdAt(), r.updatedAt()), "sortKey").toString(),
                r -> r.id().value());
        if (!countMatches) {
            return result;
        }
        long total = after.isEmpty() && !page.truncated() ? page.rows().size()
                : tasks.count(project, filter, dates, milestoneId);
        return result.withMatchingCount(total);
    }

    public Page<CriterionItem> criteria(CriteriaQuery q) {
        return criteria(q, DateRange.NONE);
    }

    public Page<CriterionItem> criteria(CriteriaQuery q, DateRange range) {
        return criteria(q, range, false);
    }

    public Page<CriterionItem> criteria(CriteriaQuery q, DateRange range, boolean countMatches) {
        DateQuery dates = range.query();
        ProjectId project = requireProject(q.project());
        CriterionState state = q.state() == null ? null
                : Tokens.parseName("state", q.state(), CriterionState.values());
        MaxRows maxRows = cursors.maxRows(q.maxRows());
        boolean narrowed = MilestoneFilters.named(q.milestoneId(), q.milestone());
        // the cursor is checked first, as in every list (its criteria hold the milestone as given, not its id)
        Object criteriaKey = dates.cursorCriteria(milestoneKey(project,
                new CriterionQueryRepository.Filter(state, null, archivedFilter(narrowed, q.archived())),
                q.milestoneId(), q.milestone()));
        var after = cursors.decode(q.cursor(), PageCursor.Kind.CRITERIA, criteriaKey)
                .map(pos -> criterionPosition(pos, dates));
        String milestoneId = MilestoneFilters.resolve(milestones, project, q.milestoneId(), q.milestone());
        CriterionQueryRepository.Filter filter = new CriterionQueryRepository.Filter(state, milestoneId,
                archivedFilter(narrowed, q.archived()));
        var page = after.map(position -> criteria.page(project, filter, maxRows, dates, position))
                .orElseGet(() -> criteria.page(project, filter, maxRows, dates, null));
        var result = cursors.page(page, PageCursor.Kind.CRITERIA, criteriaKey,
                r -> new CriterionItem(r.id().value(), r.milestone(), r.milestoneId(), r.goalLabel(), r.code(),
                        Texts.orEmpty(r.criterionText()), r.state().name(), r.version(), r.createdAt(), r.updatedAt()),
                r -> criterionSortKey(r, dates),
                r -> r.id().value());
        if (!countMatches) {
            return result;
        }
        long total = after.isEmpty() && !page.truncated() ? page.rows().size()
                : criteria.count(project, filter, dates);
        return result.withMatchingCount(total);
    }

    /** Per-milestone readiness rollups for a project, the most recent milestone (by sort order) first. */
    public List<MilestoneRollup> milestoneRollups(String project, boolean archived, @Nullable String milestone) {
        ProjectId projectId = requireProject(project);
        String name = TextRule.MILESTONE_NAME.optional(milestone);
        String milestoneId = MilestoneFilters.resolve(milestones, projectId, null, name);
        return criteria.milestoneRollups(projectId, archivedFilter(milestoneId != null, archived), milestoneId).stream()
                .map(r -> new MilestoneRollup(r.milestone(), r.total(), r.met(), r.completed(), r.active(),
                        r.planned(), r.notMet(), r.unknown(), r.milestoneId()))
                .toList();
    }

    /** Batched counts of linked issues, specs, and tasks for a page of criterion ids. */
    public Map<String, CriterionLinkCounts> criterionLinkCounts(@Nullable Collection<String> criterionIds) {
        if (criterionIds == null || criterionIds.isEmpty()) {
            return Map.of();
        }
        Map<String, CriterionQueryRepository.LinkCounts> raw = criteria.linkCounts(criterionIds);
        Map<String, CriterionLinkCounts> out = new HashMap<>(raw.size());
        for (Map.Entry<String, CriterionQueryRepository.LinkCounts> e : raw.entrySet()) {
            CriterionQueryRepository.LinkCounts c = e.getValue();
            out.put(e.getKey(), new CriterionLinkCounts(c.issues(), c.specs(), c.tasks()));
        }
        return out;
    }

    private static ProjectId requireProject(@Nullable String raw) {
        if (raw == null || raw.isBlank()) {
            throw ValidationException.invalid("project", ValidationReason.REQUIRED);
        }
        return ProjectId.of(raw);
    }

    /**
     * The archive narrowing of the criteria and of their roll-ups: a milestone named explicitly is shown whatever its
     * lifecycle (an archived milestone is reachable by its name), otherwise {@code archived} picks one side.
     */
    private static @Nullable Boolean archivedFilter(boolean narrowed, boolean archived) {
        return narrowed && !archived ? null : archived;
    }

    private static List<String> milestoneKey(ProjectId project, Object filter, @Nullable String milestoneId,
            @Nullable String name) {
        return !MilestoneFilters.named(milestoneId, name) ? List.of(project.value(), filter.toString())
                : List.of(project.value(), filter.toString(), MilestoneFilters.cursorKey(milestoneId, name));
    }

    private static @Nullable String checkOwner(@Nullable String owner) {
        if (owner != null && owner.codePointCount(0, owner.length()) > MAX_OWNER_CHARS) {
            throw ValidationException.invalid("owner", ValidationReason.MUST_BE_AT_MOST_CHARS,
                    Integer.toString(MAX_OWNER_CHARS));
        }
        return owner;
    }

    private static @Nullable AttentionKind parseAttention(@Nullable String raw, HistoryEntity entity) {
        if (raw == null) {
            return null;
        }
        List<AttentionKind> allowedKinds = java.util.Arrays.stream(AttentionKind.values())
                .filter(k -> k.entity() == entity)
                .toList();
        AttentionKind parsed = Tokens.parseName("attention", raw, AttentionKind.values());
        if (parsed.entity() != entity) {
            throw ValidationException.invalid("attention", ValidationReason.UNKNOWN_VALUE,
                    allowedKinds.stream().map(Enum::name).toList(), raw);
        }
        return parsed;
    }

    private boolean isTaskAllowed(TaskId taskId, Set<ProjectId> allowedProjects) {
        List<EntityLookupRepository.Found> found = entityLookup.tasks(List.of(taskId.value()));
        if (found.isEmpty()) {
            return false;
        }
        String taskProject = found.getFirst().projectId();
        return taskProject != null && allowedProjects.contains(ProjectId.of(taskProject));
    }

    private @Nullable Set<String> allowedMergedTargets(List<IssueSummary> rows,
            @Nullable Set<ProjectId> allowedProjects) {
        if (allowedProjects == null) {
            return null;
        }
        Set<String> targetIds = new LinkedHashSet<>();
        for (IssueSummary row : rows) {
            if (row.mergedInto() != null) {
                targetIds.add(row.mergedInto().value());
            }
        }
        if (targetIds.isEmpty()) {
            return Set.of();
        }
        Set<String> permitted = new LinkedHashSet<>();
        for (EntityLookupRepository.Found target : entityLookup.issues(targetIds)) {
            if (target.projectId() != null && allowedProjects.contains(ProjectId.of(target.projectId()))) {
                permitted.add(target.id());
            }
        }
        return permitted;
    }

    private static IssueItem toIssueItem(IssueSummary r, List<String> milestones,
            @Nullable Set<String> allowedMergedTargets) {
        String mergedInto = r.mergedInto() == null ? null : r.mergedInto().value();
        if (mergedInto != null && allowedMergedTargets != null && !allowedMergedTargets.contains(mergedInto)) {
            mergedInto = null;
        }
        return new IssueItem(r.id().value(), r.title(), r.category().value(), r.severity().value(), r.status().name(),
                mergedInto, r.owner(), r.version(), r.createdAt(), r.updatedAt(), milestones);
    }

    private static SpecItem toSpecItem(SpecSummary r, List<String> milestones) {
        return new SpecItem(r.id().value(), r.parentId() == null ? null : r.parentId().value(), r.title(),
                r.status().name(), r.priority(), r.ownerActorId(), r.version(), r.createdAt(), r.updatedAt(),
                milestones);
    }

    private static IssueQueryRepository.Position issuePosition(Cursors.Position pos) {
        try {
            if (pos.sortKey() == null) {
                throw ValidationException.invalid("cursor", ValidationReason.CURSOR_DAMAGED);
            }
            return new IssueQueryRepository.Position(UtcInstant.parse("cursor", pos.sortKey()).value(),
                    IssueId.of(pos.id()));
        } catch (ValidationException invalid) {
            throw ValidationException.invalid("cursor", ValidationReason.CURSOR_DAMAGED, invalid);
        }
    }

    private static SpecQueryRepository.Position specPosition(Cursors.Position pos) {
        try {
            if (pos.sortKey() == null) {
                throw ValidationException.invalid("cursor", ValidationReason.CURSOR_DAMAGED);
            }
            return new SpecQueryRepository.Position(UtcInstant.parse("cursor", pos.sortKey()).value(),
                    SpecId.of(pos.id()));
        } catch (ValidationException invalid) {
            throw ValidationException.invalid("cursor", ValidationReason.CURSOR_DAMAGED, invalid);
        }
    }

    private static TaskQueryRepository.Position taskPosition(Cursors.Position pos) {
        try {
            if (pos.sortKey() == null) {
                throw ValidationException.invalid("cursor", ValidationReason.CURSOR_DAMAGED);
            }
            return new TaskQueryRepository.Position(UtcInstant.parse("cursor", pos.sortKey()).value(),
                    TaskId.of(pos.id()));
        } catch (ValidationException invalid) {
            throw ValidationException.invalid("cursor", ValidationReason.CURSOR_DAMAGED, invalid);
        }
    }

    private static @Nullable String criterionSortKey(CriterionQueryRepository.CriterionSummary row, DateQuery dates) {
        Instant time = dates.sortKey(row.createdAt(), row.updatedAt());
        return dates.sort() == null || time == null ? null : time.toString();
    }

    private static CriterionQueryRepository.Position criterionPosition(Cursors.Position pos, DateQuery dates) {
        if (dates.sort() == null && pos.sortKey() != null) {
            throw ValidationException.invalid("cursor", ValidationReason.CURSOR_DAMAGED);
        }
        try {
            Instant time = pos.sortKey() == null ? null : UtcInstant.parse("cursor", pos.sortKey()).value();
            return new CriterionQueryRepository.Position(time, CriterionId.of(pos.id()));
        } catch (ValidationException invalid) {
            throw ValidationException.invalid("cursor", ValidationReason.CURSOR_DAMAGED, invalid);
        }
    }
}
