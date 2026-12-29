// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.read;

import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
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
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.IssueStatus;
import org.veridger.domain.rule.SpecStatus;
import org.veridger.domain.rule.TaskState;
import org.veridger.domain.value.CodeValue;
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
 * Project-scoped keyset lists of issues, specifications and tasks.
 */
@Service
@Transactional(readOnly = true)
@RequiredArgsConstructor
public class ListService {

    public record IssuesQuery(@Nullable String project, @Nullable String status, @Nullable String severity,
            @Nullable String category, @Nullable String createdFrom, @Nullable String createdTo,
            @Nullable String owner, @Nullable String attention, @Nullable String taskId, @Nullable String order,
            @Nullable Number maxRows, @Nullable String cursor, @Nullable String milestone,
            @Nullable String milestoneId, @Nullable String text) {

        public IssuesQuery(@Nullable String project, @Nullable String status, @Nullable String severity,
                @Nullable String category, @Nullable String createdFrom, @Nullable String createdTo,
                @Nullable String owner, @Nullable String attention, @Nullable String taskId, @Nullable String order,
                @Nullable Number maxRows, @Nullable String cursor, @Nullable String milestone,
                @Nullable String milestoneId) {
            this(project, status, severity, category, createdFrom, createdTo, owner, attention, taskId, order,
                    maxRows, cursor, milestone, milestoneId, null);
        }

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
            owner = Texts.nullIfBlank(owner);
            attention = Texts.nullIfBlank(attention);
            milestone = TextRule.MILESTONE_NAME.optional(milestone);
            milestoneId = MilestoneIds.optional(milestoneId);
        }
    }

    public record SpecsQuery(@Nullable String project, @Nullable String status, @Nullable String parentId,
            @Nullable String priority, @Nullable String owner, @Nullable String attention, @Nullable Number maxRows,
            @Nullable String cursor, @Nullable String milestone, @Nullable String milestoneId, @Nullable String text) {

        public SpecsQuery(@Nullable String project, @Nullable String status, @Nullable String parentId,
                @Nullable String priority, @Nullable String owner, @Nullable String attention,
                @Nullable Number maxRows, @Nullable String cursor, @Nullable String milestone,
                @Nullable String milestoneId) {
            this(project, status, parentId, priority, owner, attention, maxRows, cursor, milestone, milestoneId, null);
        }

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
            owner = Texts.nullIfBlank(owner);
            attention = Texts.nullIfBlank(attention);
            milestone = TextRule.MILESTONE_NAME.optional(milestone);
            milestoneId = MilestoneIds.optional(milestoneId);
        }
    }

    public record TasksQuery(@Nullable String project, @Nullable String state, @Nullable String owner,
            @Nullable String attention, @Nullable Number maxRows, @Nullable String cursor, @Nullable String milestone,
            @Nullable String milestoneId, @Nullable String text) {

        public TasksQuery(@Nullable String project, @Nullable String state, @Nullable String owner,
                @Nullable String attention, @Nullable Number maxRows, @Nullable String cursor,
                @Nullable String milestone, @Nullable String milestoneId) {
            this(project, state, owner, attention, maxRows, cursor, milestone, milestoneId, null);
        }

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
            owner = Texts.nullIfBlank(owner);
            attention = Texts.nullIfBlank(attention);
            milestone = TextRule.MILESTONE_NAME.optional(milestone);
            milestoneId = MilestoneIds.optional(milestoneId);
        }
    }

    public record IssueItem(String id, String title, String category, String severity, String status,
            @Nullable String mergedInto, @Nullable String owner, long version, Instant createdAt, Instant updatedAt,
            List<String> milestones) {

        /** The row with its milestones in another order. */
        public IssueItem withMilestones(List<String> names) {
            return new IssueItem(id, title, category, severity, status, mergedInto, owner, version, createdAt, updatedAt,
                    names);
        }
    }

    public record SpecItem(String id, @Nullable String parentId, String title, String status,
            @Nullable String priority, @Nullable String ownerActorId, long version, Instant createdAt,
            Instant updatedAt, List<String> milestones) {

        /** The row with its milestones in another order. */
        public SpecItem withMilestones(List<String> names) {
            return new SpecItem(id, parentId, title, status, priority, ownerActorId, version, createdAt, updatedAt, names);
        }
    }

    public record TaskItem(String id, String title, String state, @Nullable String ownerActorId, long version,
            Instant createdAt, Instant updatedAt, List<String> milestones) {

        /** The row with its milestones in another order. */
        public TaskItem withMilestones(List<String> names) {
            return new TaskItem(id, title, state, ownerActorId, version, createdAt, updatedAt, names);
        }
    }

    private static final int MAX_OWNER_CHARS = 200;

    private final IssueQueryRepository issues;
    private final SpecQueryRepository specs;
    private final TaskQueryRepository tasks;
    private final Cursors cursors;
    private final MilestoneRepository milestones;
    private final EntityLookupRepository entityLookup;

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
        ProjectId project = Texts.requiredProject(q.project());
        IssueStatus status = Texts.given(q.status(), raw -> Tokens.parseName("status", raw, IssueStatus.values()));
        CodeValue severity = Texts.given(q.severity(), CodeValue::of);
        CodeValue category = Texts.given(q.category(), CodeValue::of);
        Instant from = Texts.given(q.createdFrom(), raw -> UtcInstant.parse("created_from", raw).value());
        Instant to = Texts.given(q.createdTo(), raw -> UtcInstant.parse("created_to", raw).value());
        String owner = checkOwner(q.owner());
        AttentionKind attention = parseAttention(q.attention(), HistoryEntity.ISSUE);
        TaskId taskId = Texts.given(q.taskId(), TaskId::of);
        IssueQueryRepository.Order order = Objects.requireNonNullElse(
                Texts.given(q.order(), raw -> Tokens.parseName("order", raw, IssueQueryRepository.Order.values())),
                IssueQueryRepository.Order.NEWEST_FIRST);
        MaxRows maxRows = cursors.maxRows(q.maxRows());
        IssueQueryRepository.Filter filter = new IssueQueryRepository.Filter(status, severity, category, from, to,
                owner, attention, taskId, Texts.searchText(q.text()));
        List<String> key = !MilestoneFilters.named(q.milestoneId(), q.milestone())
                ? List.of(project.value(), filterKey(filter, filter.text()), order.name())
                : List.of(project.value(), filterKey(filter, filter.text()), order.name(),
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
        ProjectId project = Texts.requiredProject(q.project());
        SpecStatus status = Texts.given(q.status(), raw -> Tokens.parseName("status", raw, SpecStatus.values()));
        SpecId parentId = Texts.given(q.parentId(), SpecId::of);
        String priority = Texts.given(q.priority(), TextRule.PRIORITY::required);
        String owner = checkOwner(q.owner());
        AttentionKind attention = parseAttention(q.attention(), HistoryEntity.SPEC);
        MaxRows maxRows = cursors.maxRows(q.maxRows());
        SpecQueryRepository.Filter filter = new SpecQueryRepository.Filter(status, parentId, priority, owner,
                attention, Texts.searchText(q.text()));
        Object criteriaKey = dates.cursorCriteria(
                milestoneKey(project, filterKey(filter, filter.text()), q.milestoneId(), q.milestone()));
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
        ProjectId project = Texts.requiredProject(q.project());
        TaskState state = Texts.given(q.state(), raw -> Tokens.parseName("state", raw, TaskState.values()));
        String owner = checkOwner(q.owner());
        AttentionKind attention = parseAttention(q.attention(), HistoryEntity.TASK);
        MaxRows maxRows = cursors.maxRows(q.maxRows());
        TaskQueryRepository.Filter filter = new TaskQueryRepository.Filter(state, owner, attention,
                Texts.searchText(q.text()));
        Object criteriaKey = dates.cursorCriteria(
                milestoneKey(project, filterKey(filter, filter.text()), q.milestoneId(), q.milestone()));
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

    /**
     * What the cursor of a list says about its filter. The searched text is a part of it only when there is one, so that a cursor
     * from before the lists could be searched still leads to its next page.
     */
    private static String filterKey(Record filter, @Nullable String text) {
        String all = filter.toString();
        return text != null ? all : all.substring(0, all.lastIndexOf(", text=")) + "]";
    }

    private static List<String> milestoneKey(ProjectId project, String filter, @Nullable String milestoneId,
            @Nullable String name) {
        return !MilestoneFilters.named(milestoneId, name) ? List.of(project.value(), filter)
                : List.of(project.value(), filter, MilestoneFilters.cursorKey(milestoneId, name));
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
}
