// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.read;

import com.fasterxml.jackson.annotation.JsonIgnore;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;
import org.veridger.application.tests.SpecCases;
import org.veridger.database.repository.InLists;
import org.veridger.database.repository.CriterionRepository;
import org.veridger.database.repository.CriterionVersionArchiveRepository;
import org.veridger.database.repository.DeliverableRepository;
import org.veridger.database.repository.EntityLookupRepository;
import org.veridger.database.repository.HistoryQueryRepository;
import org.veridger.database.repository.IssueCaseRepository;
import org.veridger.database.repository.IssueRepository;
import org.veridger.database.repository.LinkRepository;
import org.veridger.database.repository.MergeChainRepository;
import org.veridger.database.repository.MilestoneRepository;
import org.veridger.database.repository.SpecRepository;
import org.veridger.database.repository.TaskRepository;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.LookupException;
import org.veridger.domain.model.Criterion;
import org.veridger.domain.model.CriterionLink;
import org.veridger.domain.model.Deliverable;
import org.veridger.domain.model.Issue;
import org.veridger.domain.model.IssueCase;
import org.veridger.domain.model.IssueRelation;
import org.veridger.domain.model.Spec;
import org.veridger.domain.model.Task;
import org.veridger.domain.rule.DeliverableTarget;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.HistoryOp;
import org.veridger.domain.rule.RelationEnd;
import org.veridger.domain.rule.SpecReports;
import org.veridger.domain.rule.SpecStatus;
import org.veridger.domain.rule.SpecTransition;
import org.veridger.domain.rule.TaskReports;
import org.veridger.domain.rule.TaskState;
import org.veridger.domain.rule.TaskTransition;
import org.veridger.domain.value.CriterionId;
import org.veridger.domain.value.IssueId;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.SpecId;
import org.veridger.domain.value.TaskId;
import org.veridger.domain.value.Tokens;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Full details of one issue, one specification, one task, or one milestone criterion, including deliverables, links,
 * observations, and recent history.
 */
@Service
@Transactional(readOnly = true)
public class DetailService {

    public static final int RECENT_CHANGES = 5;

    public record LastChange(Instant at, String author, @Nullable String login, String assurance, String op,
            String reason) {
    }

    public record DeliverableView(long id, String kind, String deliverableRef, @Nullable String location,
            @Nullable String summary, @Nullable String checkRef, @Nullable String checkResult,
            @Nullable Instant checkedAt, @Nullable String attachmentId, String by, Instant at) {
    }

    public record TaskRef(String task, String state, @Nullable String owner) {
    }

    public record CaseView(String source, String issue, @Nullable Long caseId, String observation,
            @Nullable String evidence, @Nullable String sourceQuote, @Nullable Instant observedAt,
            @Nullable String by, Instant at, @Nullable String attachmentId) {
    }

    public record RelationView(String kind, String other, RelationEnd end) {
    }

    public record ChangeSummary(long id, Instant at, String author, String op, String reason) {
    }

    /** A milestone that holds an item: its id (stable across renames) and its current name. */
    public record MilestoneRef(String milestoneId, String name) {

        /** The names of {@code refs}, in their order. */
        public static List<String> names(List<MilestoneRef> refs) {
            return refs.stream().map(MilestoneRef::name).toList();
        }
    }

    public record IssueDetail(String id, String projectId, String title, String category, String severity,
            String status, @Nullable String mergedInto, String symptom, String rootCause,
            @Nullable String ownerActorId, long version, Instant updatedAt, String createdBy,
            @Nullable String resolvedBy, @Nullable Instant resolvedAt, @Nullable LastChange lastChange,
            List<DeliverableView> deliverables, List<TaskRef> tasks, List<String> specs, List<String> criteria,
            List<CaseView> cases, List<RelationView> relations, List<ChangeSummary> recentChanges,
            List<MilestoneRef> milestones, @JsonIgnore Instant createdAt) {
    }

    public record SpecDetail(String id, String projectId, @Nullable String parentId, String title, String summary,
            String acceptanceCriteria, @Nullable String priority, String status, @Nullable String ownerActorId,
            @Nullable String originRef, @Nullable String originQuote, long version, Instant createdAt,
            Instant updatedAt, String createdBy, @Nullable String completedBy, @Nullable LastChange lastChange,
            List<DeliverableView> deliverables, List<String> childSpecs,
            List<String> tasks, List<String> issues, List<String> criteria, List<ChangeSummary> recentChanges,
            List<MilestoneRef> milestones, List<SpecCases.SpecCase> testCases) {
    }

    public record TaskDetail(String id, String projectId, String title, String purpose, String successCondition,
            @Nullable String originRef, @Nullable String originQuote, String state, @Nullable String ownerActorId,
            long version, Instant createdAt, Instant updatedAt, String createdBy, @Nullable String completedBy,
            List<DeliverableView> deliverables,
            List<String> issues, List<String> specs, List<String> criteria,
            List<MilestoneRef> milestones) {
    }

    /**
     * A 12.x link of the criterion to a version other than its own milestone, kept in the read-only archive of such links: the
     * version name and id as the link had them, the milestone the version became (its id and current name), where the link
     * was restored from, and when. It is shown only; the criterion has no place in that milestone.
     */
    public record ArchivedVersionLink(String versionName, @Nullable String versionId, String milestoneId,
            @Nullable String milestone, String source, Instant restoredAt) {
    }

    public record CriterionDetail(String id, String projectId, @Nullable String milestone, String milestoneId,
            @Nullable String goalLabel, @Nullable String code, String criterionText, String state, long version,
            String createdBy, @Nullable LastChange lastChange,
            List<String> issues, List<String> specs, List<String> tasks, List<ChangeSummary> recentChanges,
            List<ArchivedVersionLink> archivedVersionLinks, @JsonIgnore @Nullable Instant createdAt) {
    }

    private final IssueRepository issues;
    private final SpecRepository specs;
    private final TaskRepository tasks;
    private final CriterionRepository criteria;
    private final DeliverableRepository deliverables;
    private final IssueCaseRepository cases;
    private final LinkRepository links;
    private final MergeChainRepository mergeChain;
    private final HistoryQueryRepository historyQueries;
    private final EntityLookupRepository entityLookup;
    private final MilestoneRepository milestones;
    private final CriterionVersionArchiveRepository versionArchive;
    private final SpecCases specCases;

    public DetailService(IssueRepository issues, SpecRepository specs, TaskRepository tasks,
            CriterionRepository criteria, DeliverableRepository deliverables, IssueCaseRepository cases,
            LinkRepository links, MergeChainRepository mergeChain, HistoryQueryRepository historyQueries,
            EntityLookupRepository entityLookup, MilestoneRepository milestones,
            CriterionVersionArchiveRepository versionArchive, SpecCases specCases) {
        this.issues = issues;
        this.specs = specs;
        this.tasks = tasks;
        this.criteria = criteria;
        this.deliverables = deliverables;
        this.cases = cases;
        this.links = links;
        this.mergeChain = mergeChain;
        this.historyQueries = historyQueries;
        this.entityLookup = entityLookup;
        this.milestones = milestones;
        this.versionArchive = versionArchive;
        this.specCases = specCases;
    }

    private record HistoryDigest(@Nullable LastChange lastChange, List<ChangeSummary> recentChanges) {
    }

    public record Details(List<IssueDetail> issues, List<SpecDetail> specs, List<TaskDetail> tasks,
            List<CriterionDetail> criteria) {
    }

    public Details details(List<GetService.Item> items) {
        return details(items, null);
    }

    public Details details(List<GetService.Item> items, @Nullable Set<ProjectId> allowedProjects) {
        return new Details(detailsOf(items, HistoryEntity.ISSUE, ids -> issuesById(ids, allowedProjects)),
                detailsOf(items, HistoryEntity.SPEC, ids -> specsById(ids, allowedProjects)),
                detailsOf(items, HistoryEntity.TASK, ids -> tasksById(ids, allowedProjects)),
                detailsOf(items, HistoryEntity.CRITERION, ids -> criteriaById(ids, allowedProjects)));
    }

    /**
     * The details of the items of one kind in the order of the request (a repeated id repeats its detail): the kind is
     * read for all of its ids at once, so the statements follow the kinds and not the ids.
     */
    private static <T> List<T> detailsOf(List<GetService.Item> items, HistoryEntity entity,
            Function<List<String>, Map<String, T>> read) {
        List<String> ids = items.stream().filter(item -> Objects.equals(entity.token(), item.entity()))
                .map(GetService.Item::id).toList();
        if (ids.isEmpty()) {
            return List.of();
        }
        Map<String, T> byId = read.apply(ids.stream().distinct().toList());
        return ids.stream().map(byId::get).toList();
    }

    public IssueDetail issue(String rawId) {
        return issue(rawId, null);
    }

    public IssueDetail issue(String rawId, @Nullable Set<ProjectId> allowedProjects) {
        return issuesById(List.of(rawId), allowedProjects).get(rawId);
    }

    public SpecDetail spec(String rawId) {
        return spec(rawId, null);
    }

    public SpecDetail spec(String rawId, @Nullable Set<ProjectId> allowedProjects) {
        return specsById(List.of(rawId), allowedProjects).get(rawId);
    }

    public TaskDetail task(String rawId) {
        return task(rawId, null);
    }

    public TaskDetail task(String rawId, @Nullable Set<ProjectId> allowedProjects) {
        return tasksById(List.of(rawId), allowedProjects).get(rawId);
    }

    public CriterionDetail criterion(String rawId) {
        return criterion(rawId, null);
    }

    public CriterionDetail criterion(String rawId, @Nullable Set<ProjectId> allowedProjects) {
        return criteriaById(List.of(rawId), allowedProjects).get(rawId);
    }

    /** The newest {@value #RECENT_CHANGES} history summaries for one record, for console detail views without widening MCP DTOs. */
    public List<ChangeSummary> recentChanges(HistoryEntity entity, String rawId) {
        return recentDigest(entity, rawId).recentChanges();
    }

    /** The details of the issues with the given distinct ids; the first id without an issue (in the order given) is refused. */
    private Map<String, IssueDetail> issuesById(List<String> rawIds, @Nullable Set<ProjectId> allowedProjects) {
        List<IssueId> ids = rawIds.stream().map(IssueId::of).toList();
        Map<String, Issue> rows = byId(InLists.read(ids, issues::findByIdIn), row -> row.id().value());
        filterAllowedRows(rows, Issue::projectId, allowedProjects);
        requireAll(HistoryEntity.ISSUE, rawIds, rows);
        Map<String, List<Deliverable>> delivRows = deliverablesOf(DeliverableTarget.ISSUE, rawIds);
        Map<String, List<String>> taskIds = links.tasksOfIssues(rawIds);
        Map<String, EntityLookupRepository.TaskSummaryRow> taskRows = taskSummariesOf(taskIds, allowedProjects);
        Map<String, List<IssueRelation>> relationRows = links.relationsOfIssues(rawIds);
        Map<String, List<String>> specIds = filterLinkedIds(HistoryEntity.SPEC, links.specsOfIssues(rawIds), allowedProjects);
        Map<String, List<String>> criterionIds = filterLinkedIds(HistoryEntity.CRITERION,
                links.criteriaOfIssues(rawIds), allowedProjects);
        Set<String> allowedOtherIssues = allowedOtherIssues(rows, relationRows, allowedProjects);
        Map<String, HistoryDigest> digests = recentDigests(HistoryEntity.ISSUE, rawIds);
        Map<String, List<CaseView>> caseViews = casesOf(rawIds.stream().map(rows::get).toList(), allowedProjects);
        Map<String, List<MilestoneRef>> itemMilestones = milestonesOf(HistoryEntity.ISSUE,
                projectsOf(rawIds, rows, row -> row.projectId().value()));
        Map<String, IssueDetail> out = new LinkedHashMap<>();
        for (String rawId : rawIds) {
            Issue i = rows.get(rawId);
            IssueId id = i.id();
            List<Deliverable> deliv = delivRows.getOrDefault(rawId, List.of());
            Deliverable lastDeliv = deliv.isEmpty() ? null : deliv.getLast();
            List<TaskRef> taskRefs = taskIds.getOrDefault(rawId, List.of()).stream().map(taskRows::get)
                    .filter(Objects::nonNull).map(row -> new TaskRef(row.id(), row.state(), row.ownerActorId()))
                    .toList();
            List<RelationView> relations = relationRows.getOrDefault(rawId, List.of()).stream()
                    .map(r -> new RelationView(r.relation().value(),
                            (Objects.equals(r.a(), id) ? r.b() : r.a()).value(),
                            Objects.equals(r.a(), id) ? RelationEnd.A : RelationEnd.B))
                    .filter(rel -> allowedOtherIssues == null || allowedOtherIssues.contains(rel.other()))
                    .toList();
            String mergedInto = i.mergedInto() == null ? null : i.mergedInto().value();
            if (mergedInto != null && allowedOtherIssues != null && !allowedOtherIssues.contains(mergedInto)) {
                mergedInto = null;
            }
            HistoryDigest digest = digests.get(rawId);
            out.put(rawId, new IssueDetail(rawId, i.projectId().value(), i.title(),
                    Objects.requireNonNull(i.category(), "category").value(),
                    Objects.requireNonNull(i.severity(), "severity").value(), i.status().name(), mergedInto,
                    Texts.orEmpty(i.symptom()), Texts.orEmpty(i.rootCause()),
                    i.ownerActorId() != null ? i.ownerActorId().value()
                            : lastDeliv == null ? null : lastDeliv.recordedBy().value(),
                    i.version(), i.updatedAt(), Objects.requireNonNull(i.createdBy(), "createdBy").value(),
                    lastDeliv == null ? null : lastDeliv.recordedBy().value(),
                    lastDeliv == null ? null : lastDeliv.recordedAt(), digest.lastChange(),
                    toDeliverableViews(deliv), taskRefs, specIds.getOrDefault(rawId, List.of()),
                    criterionIds.getOrDefault(rawId, List.of()), caseViews.get(rawId), relations,
                    digest.recentChanges(),
                    itemMilestones.getOrDefault(rawId, List.of()),
                    i.createdAt()));
        }
        return out;
    }

    /** The details of the specs with the given distinct ids; the first id without a spec (in the order given) is refused. */
    private Map<String, SpecDetail> specsById(List<String> rawIds, @Nullable Set<ProjectId> allowedProjects) {
        List<SpecId> ids = rawIds.stream().map(SpecId::of).toList();
        Map<String, Spec> rows = byId(InLists.read(ids, specs::findByIdIn), row -> row.id().value());
        filterAllowedRows(rows, Spec::projectId, allowedProjects);
        requireAll(HistoryEntity.SPEC, rawIds, rows);
        Map<String, List<Deliverable>> delivRows = deliverablesOf(DeliverableTarget.SPEC, rawIds);
        Map<String, List<HistoryQueryRepository.TransitionRow>> transitionRows = historyQueries
                .transitionsOfEntities(HistoryEntity.SPEC, rawIds);
        Map<String, HistoryDigest> digests = recentDigests(HistoryEntity.SPEC, rawIds);
        Map<String, List<String>> children = new HashMap<>();
        for (Spec child : InLists.read(ids, specs::findByParentIdIn)) {
            if (allowedProjects == null || allowedProjects.contains(child.projectId())) {
                children.computeIfAbsent(Objects.requireNonNull(child.parentId(), "parentId").value(),
                        _ -> new ArrayList<>()).add(child.id().value());
            }
        }
        Map<String, List<String>> taskIds = filterLinkedIds(HistoryEntity.TASK, links.tasksOfSpecs(rawIds), allowedProjects);
        Map<String, List<String>> issueIds = filterLinkedIds(HistoryEntity.ISSUE, links.issuesOfSpecs(rawIds), allowedProjects);
        Map<String, List<String>> criterionIds = filterLinkedIds(HistoryEntity.CRITERION,
                links.criteriaOfSpecs(rawIds), allowedProjects);
        Map<String, List<MilestoneRef>> itemMilestones = milestonesOf(HistoryEntity.SPEC,
                projectsOf(rawIds, rows, row -> row.projectId().value()));
        Map<String, List<SpecCases.SpecCase>> testCases = new HashMap<>();
        projectsOf(rawIds, rows, row -> row.projectId().value())
                .forEach((project, ofProject) -> testCases.putAll(specCases.of(project, ofProject)));
        Map<String, SpecDetail> out = new LinkedHashMap<>();
        for (String rawId : rawIds) {
            Spec s = rows.get(rawId);
            List<Deliverable> deliv = delivRows.getOrDefault(rawId, List.of());
            List<SpecTransition> transitions = transitionRows.getOrDefault(rawId, List.of()).stream()
                    .flatMap(row -> Tokens.find(row.fromState(), SpecStatus.values())
                            .flatMap(from -> Tokens.find(row.toState(), SpecStatus.values())
                                    .map(to -> new SpecTransition(from, to, row.authorId())))
                            .stream())
                    .toList();
            String completedBy = new SpecReports(transitions)
                    .latestCompletion()
                    .map(t -> t.author().value())
                    .orElse(deliv.isEmpty() ? null : deliv.getLast().recordedBy().value());
            HistoryDigest digest = digests.get(rawId);
            out.put(rawId, new SpecDetail(rawId, s.projectId().value(),
                    s.parentId() == null ? null : s.parentId().value(), s.title(), Texts.orEmpty(s.summary()),
                    Texts.orEmpty(s.acceptanceCriteria()), s.priority(), s.status().name(),
                    s.ownerActorId() == null ? null : s.ownerActorId().value(), s.originRef(), s.originQuote(),
                    s.version(), s.createdAt(), s.updatedAt(),
                    Objects.requireNonNull(s.createdBy(), "createdBy").value(), completedBy,
                    digest.lastChange(), toDeliverableViews(deliv),
                    children.getOrDefault(rawId, List.of()).stream().sorted().toList(),
                    taskIds.getOrDefault(rawId, List.of()), issueIds.getOrDefault(rawId, List.of()),
                    criterionIds.getOrDefault(rawId, List.of()), digest.recentChanges(),
                    itemMilestones.getOrDefault(rawId, List.of()), testCases.getOrDefault(rawId, List.of())));
        }
        return out;
    }

    /** The details of the tasks with the given distinct ids; the first id without a task (in the order given) is refused. */
    private Map<String, TaskDetail> tasksById(List<String> rawIds, @Nullable Set<ProjectId> allowedProjects) {
        List<TaskId> ids = rawIds.stream().map(TaskId::of).toList();
        Map<String, Task> rows = byId(InLists.read(ids, tasks::findByIdIn), row -> row.id().value());
        filterAllowedRows(rows, Task::projectId, allowedProjects);
        requireAll(HistoryEntity.TASK, rawIds, rows);
        Map<String, List<Deliverable>> delivRows = deliverablesOf(DeliverableTarget.TASK, rawIds);
        Map<String, List<HistoryQueryRepository.TransitionRow>> transitionRows = historyQueries
                .transitionsOfEntities(HistoryEntity.TASK, rawIds);
        Map<String, List<String>> issueIds = filterLinkedIds(HistoryEntity.ISSUE, links.issuesOfTasks(rawIds), allowedProjects);
        Map<String, List<String>> specIds = filterLinkedIds(HistoryEntity.SPEC, links.specsOfTasks(rawIds), allowedProjects);
        Map<String, List<String>> criterionIds = filterLinkedIds(HistoryEntity.CRITERION,
                links.criteriaOfTasks(rawIds), allowedProjects);
        Map<String, List<MilestoneRef>> itemMilestones = milestonesOf(HistoryEntity.TASK,
                projectsOf(rawIds, rows, row -> row.projectId().value()));
        Map<String, TaskDetail> out = new LinkedHashMap<>();
        for (String rawId : rawIds) {
            Task t = rows.get(rawId);
            List<Deliverable> deliv = delivRows.getOrDefault(rawId, List.of());
            List<TaskTransition> transitions = transitionRows.getOrDefault(rawId, List.of()).stream()
                    .flatMap(row -> Tokens.find(row.fromState(), TaskState.values())
                            .flatMap(from -> Tokens.find(row.toState(), TaskState.values())
                                    .map(to -> new TaskTransition(from, to, row.authorId())))
                            .stream())
                    .toList();
            String completedBy = new TaskReports(transitions)
                    .latestReport()
                    .map(report -> report.author().value())
                    .orElse(deliv.isEmpty() ? null : deliv.getLast().recordedBy().value());
            out.put(rawId, new TaskDetail(rawId, t.projectId().value(), t.title(), Texts.orEmpty(t.purpose()),
                    Texts.orEmpty(t.successCondition()), t.originRef(), t.originQuote(), t.state().name(),
                    t.ownerActorId() == null ? null : t.ownerActorId().value(), t.version(), t.createdAt(),
                    t.updatedAt(), Objects.requireNonNull(t.createdBy(), "createdBy").value(), completedBy,
                    toDeliverableViews(deliv),
                    issueIds.getOrDefault(rawId, List.of()), specIds.getOrDefault(rawId, List.of()),
                    criterionIds.getOrDefault(rawId, List.of()), itemMilestones.getOrDefault(rawId, List.of())));
        }
        return out;
    }

    /** The details of the criteria with the given distinct ids; the first id without a criterion (in the order given) is refused. */
    private Map<String, CriterionDetail> criteriaById(List<String> rawIds, @Nullable Set<ProjectId> allowedProjects) {
        List<CriterionId> ids = rawIds.stream().map(CriterionId::of).toList();
        Map<String, Criterion> rows = byId(InLists.read(ids, criteria::findByIdIn), row -> row.id().value());
        filterAllowedRows(rows, Criterion::projectId, allowedProjects);
        requireAll(HistoryEntity.CRITERION, rawIds, rows);
        Map<String, List<CriterionLink>> linkRows = links.linksOfCriteria(rawIds);
        Set<String> allowedIssueIds = null;
        Set<String> allowedSpecIds = null;
        Set<String> allowedTaskIds = null;
        if (allowedProjects != null) {
            Set<String> allIssues = new LinkedHashSet<>();
            Set<String> allSpecs = new LinkedHashSet<>();
            Set<String> allTasks = new LinkedHashSet<>();
            for (List<CriterionLink> list : linkRows.values()) {
                for (CriterionLink link : list) {
                    if (link.issueId() != null) {
                        allIssues.add(link.issueId().value());
                    }
                    if (link.specId() != null) {
                        allSpecs.add(link.specId().value());
                    }
                    if (link.taskId() != null) {
                        allTasks.add(link.taskId().value());
                    }
                }
            }
            allowedIssueIds = allowedEntityIds(HistoryEntity.ISSUE, allIssues, allowedProjects);
            allowedSpecIds = allowedEntityIds(HistoryEntity.SPEC, allSpecs, allowedProjects);
            allowedTaskIds = allowedEntityIds(HistoryEntity.TASK, allTasks, allowedProjects);
        }
        Map<String, HistoryDigest> digests = recentDigests(HistoryEntity.CRITERION, rawIds);
        Map<String, Instant> createdAt = historyQueries.firstCreationsAt(HistoryEntity.CRITERION, rawIds);
        Map<String, List<CriterionVersionArchiveRepository.Archived>> archived = versionArchive.archivedOf(rawIds);
        List<String> milestoneIds = new ArrayList<>(rows.values().stream().map(Criterion::milestoneId).toList());
        archived.values().forEach(list -> list.forEach(row -> milestoneIds.add(row.milestoneId())));
        Map<String, String> milestoneNames = milestones.names(milestoneIds.stream().distinct().toList());
        Map<String, CriterionDetail> out = new LinkedHashMap<>();
        for (String rawId : rawIds) {
            Criterion c = rows.get(rawId);
            List<CriterionLink> linked = linkRows.getOrDefault(rawId, List.of());
            Set<String> okIssues = allowedIssueIds;
            Set<String> okSpecs = allowedSpecIds;
            Set<String> okTasks = allowedTaskIds;
            List<String> linkedIssues = linked.stream().filter(l -> l.issueId() != null)
                    .map(l -> l.issueId().value()).filter(id -> okIssues == null || okIssues.contains(id))
                    .sorted().toList();
            List<String> linkedSpecs = linked.stream().filter(l -> l.specId() != null)
                    .map(l -> l.specId().value()).filter(id -> okSpecs == null || okSpecs.contains(id))
                    .sorted().toList();
            List<String> linkedTasks = linked.stream().filter(l -> l.taskId() != null)
                    .map(l -> l.taskId().value()).filter(id -> okTasks == null || okTasks.contains(id))
                    .sorted().toList();
            HistoryDigest digest = digests.get(rawId);
            out.put(rawId, new CriterionDetail(rawId, c.projectId().value(), milestoneNames.get(c.milestoneId()),
                    c.milestoneId(), c.goalLabel(), c.code(),
                    Texts.orEmpty(c.criterionText()), c.state().name(), c.version(),
                    Objects.requireNonNull(c.createdBy(), "createdBy").value(),
                    digest.lastChange(), linkedIssues, linkedSpecs, linkedTasks, digest.recentChanges(),
                    archived.getOrDefault(rawId, List.of()).stream()
                            .map(row -> new ArchivedVersionLink(row.versionName(), row.versionId(), row.milestoneId(),
                                    milestoneNames.get(row.milestoneId()), row.source().name(), row.restoredAt()))
                            .toList(),
                    createdAt.get(rawId)));
        }
        return out;
    }

    private static <R> void filterAllowedRows(Map<String, R> rows, Function<R, ProjectId> project,
            @Nullable Set<ProjectId> allowedProjects) {
        if (allowedProjects != null) {
            rows.entrySet().removeIf(entry -> !allowedProjects.contains(project.apply(entry.getValue())));
        }
    }

    private Map<String, List<String>> filterLinkedIds(HistoryEntity kind, Map<String, List<String>> linked,
            @Nullable Set<ProjectId> allowedProjects) {
        if (allowedProjects == null || linked.isEmpty()) {
            return linked;
        }
        Set<String> all = new LinkedHashSet<>();
        linked.values().forEach(all::addAll);
        if (all.isEmpty()) {
            return linked;
        }
        Set<String> permitted = allowedEntityIds(kind, all, allowedProjects);
        Map<String, List<String>> filtered = new HashMap<>(linked.size());
        linked.forEach((owner, ids) -> filtered.put(owner, ids.stream().filter(permitted::contains).toList()));
        return filtered;
    }

    private @Nullable Set<String> allowedOtherIssues(Map<String, Issue> rows,
            Map<String, List<IssueRelation>> relationRows, @Nullable Set<ProjectId> allowedProjects) {
        if (allowedProjects == null) {
            return null;
        }
        Set<String> candidates = new LinkedHashSet<>();
        for (Issue issue : rows.values()) {
            if (issue.mergedInto() != null) {
                candidates.add(issue.mergedInto().value());
            }
            for (IssueRelation rel : relationRows.getOrDefault(issue.id().value(), List.of())) {
                candidates.add((Objects.equals(rel.a(), issue.id()) ? rel.b() : rel.a()).value());
            }
        }
        return allowedEntityIds(HistoryEntity.ISSUE, candidates, allowedProjects);
    }

    private Set<String> allowedEntityIds(HistoryEntity kind, Collection<String> ids, Set<ProjectId> allowedProjects) {
        if (ids.isEmpty()) {
            return Set.of();
        }
        List<EntityLookupRepository.Found> found = switch (kind) {
            case ISSUE -> entityLookup.issues(ids);
            case SPEC -> entityLookup.specs(ids);
            case TASK -> entityLookup.tasks(ids);
            case CRITERION -> entityLookup.criteria(ids);
            default -> List.of();
        };
        Set<String> permitted = new LinkedHashSet<>();
        for (EntityLookupRepository.Found row : found) {
            if (row.projectId() != null && allowedProjects.contains(ProjectId.of(row.projectId()))) {
                permitted.add(row.id());
            }
        }
        return permitted;
    }

    /** The rows by their id as the row holds it: an id that only differs in case from the one asked is another row. */
    private static <R> Map<String, R> byId(List<R> rows, Function<R, String> id) {
        Map<String, R> out = new HashMap<>();
        rows.forEach(row -> out.put(id.apply(row), row));
        return out;
    }

    private static void requireAll(HistoryEntity entity, List<String> rawIds, Map<String, ?> rows) {
        for (String rawId : rawIds) {
            if (!rows.containsKey(rawId)) {
                throw new LookupException(LookupCode.NOT_FOUND, List.of(entity.token(), rawId));
            }
        }
    }

    private Map<String, List<Deliverable>> deliverablesOf(DeliverableTarget target, List<String> rawIds) {
        Map<String, List<Deliverable>> out = new HashMap<>();
        for (Deliverable deliverable : InLists.read(rawIds,
                chunk -> deliverables.findByTargetEntityAndTargetIdInOrderById(target, chunk))) {
            out.computeIfAbsent(deliverable.targetId(), _ -> new ArrayList<>()).add(deliverable);
        }
        return out;
    }

    private Map<String, EntityLookupRepository.TaskSummaryRow> taskSummariesOf(Map<String, List<String>> taskIds,
            @Nullable Set<ProjectId> allowedProjects) {
        List<String> all = taskIds.values().stream().flatMap(List::stream).distinct().toList();
        List<EntityLookupRepository.TaskSummaryRow> rows = entityLookup.taskSummaries(all);
        if (allowedProjects != null) {
            rows = rows.stream()
                    .filter(row -> row.projectId() != null && allowedProjects.contains(ProjectId.of(row.projectId())))
                    .toList();
        }
        return byId(rows, EntityLookupRepository.TaskSummaryRow::id);
    }

    /** The project of each id, for the one read of the milestones of each project. */
    private static <R> Map<String, List<String>> projectsOf(List<String> rawIds, Map<String, R> rows,
            Function<R, String> project) {
        Map<String, List<String>> out = new LinkedHashMap<>();
        for (String rawId : rawIds) {
            out.computeIfAbsent(project.apply(rows.get(rawId)), _ -> new ArrayList<>()).add(rawId);
        }
        return out;
    }

    /** The milestones that hold each item, by one read for each project of the items. */
    private Map<String, List<MilestoneRef>> milestonesOf(HistoryEntity kind, Map<String, List<String>> idsByProject) {
        Map<String, List<MilestoneRef>> out = new HashMap<>();
        for (Map.Entry<String, List<String>> project : idsByProject.entrySet()) {
            milestones.refsForItems(project.getKey(), kind, project.getValue()).forEach((item, refs) -> out.put(item,
                    refs.stream().map(ref -> new MilestoneRef(ref.id(), ref.name())).toList()));
        }
        return out;
    }

    private static List<DeliverableView> toDeliverableViews(List<Deliverable> rows) {
        return rows.stream().map(d -> new DeliverableView(d.id(), d.kind().value(), d.deliverableRef(), d.location(),
                d.summary(), d.checkRef(), d.checkResult() == null ? null : d.checkResult().token(), d.checkedAt(),
                d.attachmentId(), d.recordedBy().value(), d.recordedAt())).toList();
    }

    /**
     * The digest of each id, read by id: the newest five rows of an id are five rows of the index on the entity and its id,
     * while one read for all the ids has to read the whole history of every one of them.
     */
    private Map<String, HistoryDigest> recentDigests(HistoryEntity entity, List<String> rawIds) {
        Map<String, HistoryDigest> out = new HashMap<>();
        for (String rawId : rawIds) {
            out.put(rawId, recentDigest(entity, rawId));
        }
        return out;
    }

    private HistoryDigest recentDigest(HistoryEntity entity, String rawId) {
        List<HistoryQueryRepository.SummaryRow> rows = historyQueries.newestSummariesOfEntity(entity, rawId, false,
                RECENT_CHANGES);
        if (rows.isEmpty()) {
            return new HistoryDigest(null, List.of());
        }
        List<ChangeSummary> recent = new ArrayList<>(rows.size());
        LastChange last = null;
        for (HistoryQueryRepository.SummaryRow row : rows) {
            recent.add(summary(row));
            if (last == null && row.op() != HistoryOp.IMPORT) {
                last = lastChange(row);
            }
        }
        if (last == null && rows.size() == RECENT_CHANGES) {
            List<HistoryQueryRepository.SummaryRow> newestNonImport = historyQueries.newestSummariesOfEntity(entity,
                    rawId, true, 1);
            if (!newestNonImport.isEmpty()) {
                last = lastChange(newestNonImport.getFirst());
            }
        }
        return new HistoryDigest(last, recent);
    }

    /**
     * The cases of each issue, with those of the issues merged into it: the merge chains of all the roots are followed
     * level by level at once, and the cases, the merged issues and the attachments of the cases are read once for all of
     * them. Each list is sorted by the observed instant (the instant of a merged symptom is its creation), the case id
     * and the issue.
     */
    private Map<String, List<CaseView>> casesOf(List<Issue> roots, @Nullable Set<ProjectId> allowedProjects) {
        List<IssueId> rootIds = roots.stream().map(Issue::id).toList();
        Map<IssueId, Set<IssueId>> chains = mergeChain.mergedIntoEach(rootIds);
        Set<IssueId> sources = new LinkedHashSet<>(rootIds);
        chains.values().forEach(sources::addAll);
        Map<IssueId, Issue> known = new HashMap<>();
        roots.forEach(root -> known.put(root.id(), root));
        List<IssueId> merged = sources.stream().filter(source -> !known.containsKey(source)).toList();
        InLists.read(merged, issues::findByIdIn).forEach(issue -> known.put(issue.id(), issue));
        if (allowedProjects != null) {
            sources.removeIf(source -> {
                Issue issue = known.get(source);
                return issue == null || !allowedProjects.contains(issue.projectId());
            });
        }
        Map<IssueId, List<IssueCase>> observations = new HashMap<>();
        List<String> caseKeys = new ArrayList<>();
        for (IssueCase observed : InLists.read(sources, cases::findByIssueIdInOrderById)) {
            observations.computeIfAbsent(observed.issueId(), _ -> new ArrayList<>()).add(observed);
            caseKeys.add(observed.issueId().value() + "|" + observed.id());
        }
        Map<String, String> attachments = historyQueries.caseAttachments(caseKeys);
        Map<String, List<CaseView>> out = new HashMap<>();
        for (Issue root : roots) {
            List<CaseView> views = new ArrayList<>();
            List<IssueId> own = new ArrayList<>(List.of(root.id()));
            for (IssueId chained : chains.get(root.id())) {
                if (sources.contains(chained)) {
                    own.add(chained);
                }
            }
            for (IssueId source : own) {
                for (IssueCase c : observations.getOrDefault(source, List.of())) {
                    views.add(new CaseView("case", source.value(), c.id(), c.observation(), c.evidence(),
                            c.sourceQuote(), c.observedAt(), c.recordedBy().value(), c.recordedAt(),
                            attachments.get(source.value() + "|" + c.id())));
                }
                if (!Objects.equals(source, root.id())) {
                    Issue mergedIssue = Optional.ofNullable(known.get(source)).orElseThrow();
                    views.add(new CaseView("merged_symptom", source.value(), null,
                            Texts.orEmpty(mergedIssue.symptom()), null, null, null, null, mergedIssue.createdAt(),
                            null));
                }
            }
            views.sort(Comparator.comparing((CaseView c) -> c.observedAt() != null ? c.observedAt() : c.at())
                    .thenComparing(c -> c.caseId() == null ? Long.MIN_VALUE : c.caseId())
                    .thenComparing(CaseView::issue));
            out.put(root.id().value(), views);
        }
        return out;
    }

    private static LastChange lastChange(HistoryQueryRepository.SummaryRow h) {
        return new LastChange(h.at(), h.authorId().value(), h.login(), h.actorAssurance().name(), h.op().name(),
                h.reason());
    }

    private static ChangeSummary summary(HistoryQueryRepository.SummaryRow h) {
        return new ChangeSummary(h.id(), h.at(), h.authorId().value(), h.op().name(), h.reason());
    }
}
