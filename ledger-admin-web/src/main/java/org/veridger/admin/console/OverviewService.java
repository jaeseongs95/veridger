// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.veridger.application.admin.ChoiceLists;
import org.veridger.application.admin.MilestoneService;
import org.veridger.application.admin.PageModel;
import org.veridger.application.admin.PageSessions;
import org.veridger.application.read.AttentionService;
import org.veridger.application.read.AttentionService.AttentionQuery;
import org.veridger.application.read.CatalogService.ProjectView;
import org.veridger.application.read.Page;
import org.veridger.application.read.StatsService;
import org.veridger.application.read.StatsService.Stats;
import org.veridger.application.read.StatsService.StatsQuery;
import org.veridger.domain.model.LedgerSession;
import org.veridger.domain.rule.AttentionKind;
import org.veridger.domain.rule.CriterionState;
import org.veridger.domain.rule.IssueStatus;
import org.veridger.domain.rule.MilestoneReadinessState;
import org.veridger.domain.rule.SpecStatus;
import org.veridger.domain.rule.TaskState;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.MessageSource;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

/**
 * What the overview shows (the page and the JSON of {@code /api/overview}): MCP status, counts, attention. It is the service of
 * the overview screen of the admin: the handlers of the page and of the JSON make one call of it.
 */
@Service
public class OverviewService {

    public static final int OVERVIEW_MILESTONE_LIMIT = 6;
    /** Explicit query value selecting all projects even when a default project is configured. */
    public static final String ALL_PROJECTS = "*";

    private static final int SHOWN = 25;
    private static final int DRILLDOWN_LIMIT = 200;
    private static final int COUNTED = 1000;

    private static final AttentionKind[] PRIORITY_ORDER = {
        AttentionKind.RESOLVED_THEN_FAILED,
        AttentionKind.DONE_THEN_FAILED,
        AttentionKind.SPEC_COMPLETED_NOT_VERIFIED,
        AttentionKind.CRITERION_COMPLETED_NOT_VERIFIED,
        AttentionKind.DONE_NOT_VERIFIED,
        AttentionKind.RESOLVED_TESTS_WAIVED,
        AttentionKind.DONE_TESTS_WAIVED,
        AttentionKind.CRITERION_NOT_MET,
        AttentionKind.OPEN_WITH_DELIVERABLE,
        AttentionKind.RESOLVED_WITHOUT_DELIVERABLE,
        AttentionKind.OPEN_NO_OWNER,
        AttentionKind.TASK_UNKNOWN
    };

    private static final AttentionKind[] HYGIENE_KINDS = {
        AttentionKind.OPEN_WITH_DELIVERABLE,
        AttentionKind.RESOLVED_WITHOUT_DELIVERABLE,
        AttentionKind.OPEN_NO_OWNER,
        AttentionKind.TASK_UNKNOWN
    };

    /** The kinds counted by their attention query; the others are read from the counts of the statistics. */
    private static final Set<AttentionKind> QUERIED_ATTENTION_KINDS = EnumSet.of(
            AttentionKind.OPEN_WITH_DELIVERABLE,
            AttentionKind.RESOLVED_WITHOUT_DELIVERABLE,
            AttentionKind.OPEN_NO_OWNER,
            AttentionKind.RESOLVED_TESTS_WAIVED,
            AttentionKind.RESOLVED_THEN_FAILED,
            AttentionKind.DONE_TESTS_WAIVED,
            AttentionKind.DONE_THEN_FAILED);

    /** The number of items of one attention kind; {@code atLeast} when the count stopped at the largest page. */
    public record AttentionCount(AttentionKind kind, int count, boolean atLeast) {
    }

    /** Bounded sum of hygiene attention counts. */
    public record BoundedTotal(int count, boolean atLeast) {
    }

    public record Overview(McpStatus mcp, List<ProjectView> projects, String project, Stats stats,
            List<AttentionCount> attentionCounts, List<AttentionService.Item> attention, boolean moreAttention) {
    }

    /** Enriched cockpit model for the HTML overview page while keeping {@link Overview} JSON untouched. */
    public record ConsoleOverview(Overview base, List<AttentionService.HydratedItem> attentionItems,
            List<AttentionCount> activeAttentionCounts, long needsVerification, long specsCompleted,
            long tasksCompleted, long criteriaCompleted, BoundedTotal hygieneAnomalies, long activeWork,
            long issuesOpen, long specsActive, long tasksActive, long criteriaActive, long blockedDisputed,
            long issuesDisputed, long specsBlocked, long tasksBlocked, long criteriaNotMet, long totalItems,
            Map<String, Long> nonZeroIssuesByStatus, Map<String, Long> nonZeroIssuesBySeverity,
            Map<String, Long> nonZeroSpecsByStatus, Map<String, Long> nonZeroTasksByState,
            Map<String, Long> nonZeroCriteriaByState) {
    }

    /** One hydrated, localized attention row returned by the inline drilldown endpoint. */
    public record AttentionRow(String kind, String kindLabel, String entity, String entityLabel, String id,
            String itemHref, String title, String ownerLabel, String updatedAtIso, String projectId,
            String projectName) {
    }

    /** Inline attention drilldown payload for {@code GET /api/overview/attention}. */
    public record AttentionDrilldown(String project, String kind, String kindLabel, List<AttentionRow> items,
            boolean truncated, String allHref) {
    }

    private final McpHealthClient mcp;
    private final ChoiceLists choices;
    private final MilestoneService milestones;
    private final StatsService stats;
    private final AttentionService attention;
    private final PageSessions pageSessions;
    private final Labels labels;
    private final Links links;
    private final SessionNames sessionNames;
    private final MessageSource messages;

    public OverviewService(McpHealthClient mcp, ChoiceLists choices, MilestoneService milestones, StatsService stats,
            AttentionService attention) {
        this(mcp, choices, milestones, stats, attention, null, null, new Links(), null, null);
    }

    public OverviewService(McpHealthClient mcp, ChoiceLists choices, MilestoneService milestones, StatsService stats,
            AttentionService attention, PageSessions pageSessions) {
        this(mcp, choices, milestones, stats, attention, pageSessions, null, new Links(), null, null);
    }

    @Autowired
    public OverviewService(McpHealthClient mcp, ChoiceLists choices, MilestoneService milestones, StatsService stats,
            AttentionService attention, PageSessions pageSessions, Labels labels, Links links,
            SessionNames sessionNames, MessageSource messages) {
        this.mcp = mcp;
        this.choices = choices;
        this.milestones = milestones;
        this.stats = stats;
        this.attention = attention;
        this.pageSessions = pageSessions;
        this.labels = labels;
        this.links = links;
        this.sessionNames = sessionNames;
        this.messages = messages;
    }

    /** The overview of a project, or of the whole ledger when {@code project} is blank or {@link #ALL_PROJECTS}. */
    public Overview overview(String project) {
        String scope = normalizeScope(project);
        return buildOverview(scope, choices.orderedProjects(), true);
    }

    private Overview buildOverview(String scope, List<ProjectView> orderedProjects, boolean loadDefaultQueue) {
        Stats currentStats = stats.stats(new StatsQuery(scope, null));
        Map<AttentionKind, AttentionService.BoundedCount> queriedCounts = attention.counts(scope, COUNTED,
                QUERIED_ATTENTION_KINDS);
        List<AttentionCount> counts = new ArrayList<>(AttentionKind.values().length);
        boolean anyAttention = false;
        for (AttentionKind kind : AttentionKind.values()) {
            AttentionCount entry = switch (kind) {
                case SPEC_COMPLETED_NOT_VERIFIED -> boundedCount(kind,
                        countOf(currentStats.specsByStatus(), SpecStatus.COMPLETED));
                case TASK_UNKNOWN -> boundedCount(kind, countOf(currentStats.tasksByState(), TaskState.UNKNOWN));
                case DONE_NOT_VERIFIED -> boundedCount(kind, countOf(currentStats.tasksByState(), TaskState.COMPLETED));
                case CRITERION_NOT_MET -> boundedCount(kind,
                        countOf(currentStats.criteriaByState(), CriterionState.NOT_MET));
                case CRITERION_COMPLETED_NOT_VERIFIED -> boundedCount(kind,
                        countOf(currentStats.criteriaByState(), CriterionState.COMPLETED));
                case OPEN_WITH_DELIVERABLE, RESOLVED_WITHOUT_DELIVERABLE, OPEN_NO_OWNER, RESOLVED_TESTS_WAIVED,
                        RESOLVED_THEN_FAILED, DONE_TESTS_WAIVED, DONE_THEN_FAILED -> {
                    AttentionService.BoundedCount bc = queriedCounts.get(kind);
                    yield bc == null ? new AttentionCount(kind, 0, false)
                            : new AttentionCount(kind, bc.count(), bc.atLeast());
                }
            };
            if (entry.count() > 0) {
                anyAttention = true;
            }
            counts.add(entry);
        }
        Page<AttentionService.Item> first = loadDefaultQueue && anyAttention
                ? attention.attention(new AttentionQuery(scope, null, SHOWN, null))
                : new Page<>(List.of(), false, null);
        return new Overview(mcp.status(), orderedProjects, scope, currentStats, counts,
                first.items(), first.truncated());
    }

    private static String normalizeScope(String project) {
        return StringUtils.hasText(project) && !ALL_PROJECTS.equals(project) ? project : null;
    }

    private static AttentionCount boundedCount(AttentionKind kind, long exact) {
        return new AttentionCount(kind, (int) Math.min(exact, COUNTED), exact > COUNTED);
    }

    /**
     * The model of the overview page: the cockpit, the overview beside it, the display names of the projects and, for one project, the
     * readiness of its versions.
     */
    public Map<String, Object> pageModel(String project) {
        List<ProjectView> ordered = choices.orderedProjects();
        String defaultProjectId = defaultProjectIdOf(ordered);
        String resolvedProject = resolveConsoleProject(project, defaultProjectId);
        return buildPageAttributes(buildConsoleOverview(resolvedProject, ordered, null), null, resolvedProject,
                defaultProjectId);
    }

    /**
     * The model and scoped page sessions of the overview page so {@link SessionNames} never loads every session in the
     * ledger when rendering {@code overview.html}.
     */
    public PageModel page(String project) {
        return page(project, null);
    }

    /**
     * Overview page with optional inline {@code attentionKind} filter (also serves as the no-JS fallback when an
     * attention chip is clicked).
     */
    public PageModel page(String project, String attentionKind) {
        List<ProjectView> ordered = choices.orderedProjects();
        String defaultProjectId = defaultProjectIdOf(ordered);
        String resolvedProject = resolveConsoleProject(project, defaultProjectId);
        AttentionKind selectedKind = parseAttentionKind(attentionKind);
        ConsoleOverview effective = buildConsoleOverview(resolvedProject, ordered, selectedKind);
        Map<String, Object> model = buildPageAttributes(effective, selectedKind, resolvedProject, defaultProjectId);
        List<LedgerSession> sessions = pageSessions == null ? null
                : pageSessions.of(effective.attentionItems().stream().map(AttentionService.HydratedItem::owner));
        return new PageModel(model, sessions);
    }

    /**
     * Inline attention drilldown JSON for the overview grid. When {@code kind} is blank, returns the combined top-25
     * attention queue; when {@code kind} names an {@link AttentionKind}, returns up to {@value #DRILLDOWN_LIMIT} rows of
     * that kind without navigating away from the overview.
     */
    public AttentionDrilldown attentionDrilldown(String project, String kind) {
        List<ProjectView> ordered = choices.orderedProjects();
        String scope = resolveConsoleProject(project, defaultProjectIdOf(ordered));
        AttentionKind parsed = parseAttentionKind(kind);
        int limit = parsed == null ? SHOWN : DRILLDOWN_LIMIT;
        Page<AttentionService.Item> page = attention.attention(
                new AttentionQuery(scope, parsed == null ? null : parsed.name(), limit, null));
        List<AttentionService.HydratedItem> hydrated = attention.hydrate(page.items());
        Map<String, String> names = projectNames(ordered);
        if (sessionNames != null && pageSessions != null) {
            sessionNames.use(pageSessions.of(hydrated.stream().map(AttentionService.HydratedItem::owner)));
        }
        Locale locale = LocaleContextHolder.getLocale();
        String none = messages == null ? "—" : messages.getMessage("common.noneValue", null, "—", locale);
        List<AttentionRow> rows = new ArrayList<>(hydrated.size());
        for (AttentionService.HydratedItem item : hydrated) {
            String kLabel = messages == null ? item.kind()
                    : messages.getMessage("attention." + item.kind(), null, item.kind(), locale);
            String eLabel = labels == null ? item.entity() : labels.entity(item.entity());
            String href = links == null ? "" : Objects.toString(links.historyItemHref(item.entity(), item.id()), "");
            String owner = item.owner() == null ? none
                    : (sessionNames == null ? item.owner() : sessionNames.label(item.owner()));
            String updatedIso = item.updatedAt() == null ? "" : item.updatedAt().toString();
            String projName = names.getOrDefault(item.projectId(), item.projectId());
            rows.add(new AttentionRow(item.kind(), kLabel, item.entity(), eLabel, item.id(), href,
                    item.title(), owner, updatedIso, item.projectId(), projName));
        }
        String kindLabel = parsed == null ? null
                : (messages == null ? parsed.name()
                        : messages.getMessage("attention." + parsed.name(), null, parsed.name(), locale));
        String allHref = parsed == null || links == null ? null : links.attentionHref(scope, parsed);
        return new AttentionDrilldown(scope, parsed == null ? null : parsed.name(), kindLabel, rows,
                page.truncated(), allHref);
    }

    private static String defaultProjectIdOf(List<ProjectView> orderedProjects) {
        if (orderedProjects == null) {
            return null;
        }
        for (ProjectView project : orderedProjects) {
            if (project.active() && project.defaultProject()) {
                return project.id();
            }
        }
        return null;
    }

    private static String resolveConsoleProject(String requested, String defaultProjectId) {
        if (ALL_PROJECTS.equals(requested)) {
            return null;
        }
        if (StringUtils.hasText(requested)) {
            return requested;
        }
        return defaultProjectId;
    }

    private static AttentionKind parseAttentionKind(String raw) {
        if (!StringUtils.hasText(raw)) {
            return null;
        }
        String candidate = raw.strip();
        for (AttentionKind kind : AttentionKind.values()) {
            if (kind.name().equalsIgnoreCase(candidate)) {
                return kind;
            }
        }
        return null;
    }

    private Map<String, Object> buildPageAttributes(ConsoleOverview console, AttentionKind selectedKind,
            String resolvedProject, String defaultProjectId) {
        Map<String, Object> model = new LinkedHashMap<>();
        model.put("console", console);
        model.put("overview", console.base());
        model.put("projectNames", projectNames(console.base().projects()));
        model.put("allProjectsToken", ALL_PROJECTS);
        model.put("defaultProjectId", defaultProjectId);
        model.put("selectedAttentionKind", selectedKind == null ? null : selectedKind.name());
        model.put("selectedAttentionAllHref", selectedKind == null || links == null ? null
                : links.attentionHref(resolvedProject, selectedKind));
        String scope = console.base().project();
        List<MilestoneService.Readiness> sorted = scope == null ? List.of()
                : sortForOverview(milestones.readiness(scope, false));
        List<MilestoneService.Readiness> shown = sorted.size() > OVERVIEW_MILESTONE_LIMIT
                ? sorted.subList(0, OVERVIEW_MILESTONE_LIMIT)
                : sorted;
        model.put("milestoneReadiness", shown);
        model.put("totalActiveMilestones", sorted.size());
        model.put("hiddenMilestoneCount", Math.max(0, sorted.size() - shown.size()));
        return model;
    }

    /**
     * Blocked milestones first, then the newest first by the order of the project (the highest sort order is the one made or
     * moved last), so the newest stays within the cap whatever the milestones are named.
     */
    private static List<MilestoneService.Readiness> sortForOverview(List<MilestoneService.Readiness> entries) {
        return entries.stream()
                .sorted(Comparator
                        .comparingInt((MilestoneService.Readiness m) -> m.readinessState() == MilestoneReadinessState.BLOCKED
                                ? 0
                                : 1)
                        .thenComparing(Comparator.comparingLong(MilestoneService.Readiness::sortOrder).reversed()))
                .toList();
    }

    /** The display name of each project by its id. */
    private static Map<String, String> projectNames(List<ProjectView> projects) {
        Map<String, String> names = new LinkedHashMap<>();
        projects.forEach(project -> names.put(project.id(), project.displayName()));
        return names;
    }

    /** Enriched cockpit model for {@code GET /}, hydrating the shown attention rows and computing live action tiles. */
    public ConsoleOverview consoleOverview(String project) {
        return buildConsoleOverview(normalizeScope(project), choices.orderedProjects(), null);
    }

    private ConsoleOverview buildConsoleOverview(String scope, List<ProjectView> orderedProjects,
            AttentionKind selectedKind) {
        Overview base = buildOverview(scope, orderedProjects, selectedKind == null);
        Stats s = base.stats();
        Map<AttentionKind, AttentionCount> byKind = new EnumMap<>(AttentionKind.class);
        for (AttentionCount c : base.attentionCounts()) {
            byKind.put(c.kind(), c);
        }
        List<AttentionCount> activeAttention = new ArrayList<>();
        for (AttentionKind kind : PRIORITY_ORDER) {
            AttentionCount c = byKind.get(kind);
            if (c != null && c.count() > 0) {
                activeAttention.add(c);
            }
        }
        int hygieneCount = 0;
        boolean hygieneAtLeast = false;
        for (AttentionKind kind : HYGIENE_KINDS) {
            AttentionCount c = byKind.get(kind);
            if (c != null) {
                hygieneCount += c.count();
                if (c.atLeast()) {
                    hygieneAtLeast = true;
                }
            }
        }
        long specsCompleted = countOf(s.specsByStatus(), SpecStatus.COMPLETED);
        long tasksCompleted = countOf(s.tasksByState(), TaskState.COMPLETED);
        long criteriaCompleted = countOf(s.criteriaByState(), CriterionState.COMPLETED);
        long needsVerification = specsCompleted + tasksCompleted + criteriaCompleted;
        long issuesOpen = countOf(s.issuesByStatus(), IssueStatus.OPEN);
        long specsActive = countOf(s.specsByStatus(), SpecStatus.ACTIVE);
        long tasksActive = countOf(s.tasksByState(), TaskState.ACTIVE);
        long criteriaActive = countOf(s.criteriaByState(), CriterionState.ACTIVE);
        long activeWork = issuesOpen + specsActive + tasksActive + criteriaActive;
        long issuesDisputed = countOf(s.issuesByStatus(), IssueStatus.DISPUTED);
        long specsBlocked = countOf(s.specsByStatus(), SpecStatus.BLOCKED);
        long tasksBlocked = countOf(s.tasksByState(), TaskState.BLOCKED);
        long criteriaNotMet = countOf(s.criteriaByState(), CriterionState.NOT_MET);
        long blockedDisputed = issuesDisputed + specsBlocked + tasksBlocked + criteriaNotMet;
        long totalItems = s.issues() + s.specs() + s.tasks() + s.criteria();
        List<AttentionService.HydratedItem> hydrated;
        Overview effectiveBase = base;
        if (selectedKind != null) {
            Page<AttentionService.Item> filteredPage = attention.attention(
                    new AttentionQuery(scope, selectedKind.name(), DRILLDOWN_LIMIT, null));
            hydrated = filteredPage.items().isEmpty() ? List.of() : attention.hydrate(filteredPage.items());
            effectiveBase = new Overview(base.mcp(), base.projects(), base.project(), base.stats(),
                    base.attentionCounts(), base.attention(), filteredPage.truncated());
        } else {
            hydrated = base.attention().isEmpty() ? List.of() : attention.hydrate(base.attention());
        }
        return new ConsoleOverview(effectiveBase, hydrated, activeAttention, needsVerification, specsCompleted,
                tasksCompleted, criteriaCompleted, new BoundedTotal(hygieneCount, hygieneAtLeast), activeWork,
                issuesOpen, specsActive, tasksActive, criteriaActive, blockedDisputed, issuesDisputed, specsBlocked,
                tasksBlocked, criteriaNotMet, totalItems, nonZero(s.issuesByStatus()), nonZero(s.issuesBySeverity()),
                nonZero(s.specsByStatus()), nonZero(s.tasksByState()), nonZero(s.criteriaByState()));
    }

    private static long countOf(Map<String, Long> map, Enum<?> key) {
        return map == null ? 0L : map.getOrDefault(key.name(), 0L);
    }

    private static Map<String, Long> nonZero(Map<String, Long> map) {
        Map<String, Long> out = new LinkedHashMap<>();
        if (map != null) {
            for (Map.Entry<String, Long> e : map.entrySet()) {
                if (e.getValue() != null && e.getValue() > 0L) {
                    out.put(e.getKey(), e.getValue());
                }
            }
        }
        return out;
    }
}
