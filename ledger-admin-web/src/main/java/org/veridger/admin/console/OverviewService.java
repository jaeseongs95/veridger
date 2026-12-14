// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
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
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

/**
 * What the overview shows (the page and the JSON of {@code /api/overview}): MCP status, counts, attention. It is the service of
 * the overview screen of the admin: the handlers of the page and of the JSON make one call of it.
 */
@Service
public class OverviewService {

    public static final int OVERVIEW_MILESTONE_LIMIT = 6;

    private static final int SHOWN = 25;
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

    private final McpHealthClient mcp;
    private final ChoiceLists choices;
    private final MilestoneService milestones;
    private final StatsService stats;
    private final AttentionService attention;
    private final PageSessions pageSessions;

    public OverviewService(McpHealthClient mcp, ChoiceLists choices, MilestoneService milestones, StatsService stats,
            AttentionService attention) {
        this(mcp, choices, milestones, stats, attention, null);
    }

    @Autowired
    public OverviewService(McpHealthClient mcp, ChoiceLists choices, MilestoneService milestones, StatsService stats,
            AttentionService attention, PageSessions pageSessions) {
        this.mcp = mcp;
        this.choices = choices;
        this.milestones = milestones;
        this.stats = stats;
        this.attention = attention;
        this.pageSessions = pageSessions;
    }

    /** The overview of a project, or of the whole ledger when {@code project} is blank. */
    public Overview overview(String project) {
        String scope = StringUtils.hasText(project) ? project : null;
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
        Page<AttentionService.Item> first = anyAttention
                ? attention.attention(new AttentionQuery(scope, null, SHOWN, null))
                : new Page<>(List.of(), false, null);
        return new Overview(mcp.status(), choices.orderedProjects(), scope, currentStats, counts,
                first.items(), first.truncated());
    }

    private static AttentionCount boundedCount(AttentionKind kind, long exact) {
        return new AttentionCount(kind, (int) Math.min(exact, COUNTED), exact > COUNTED);
    }

    /**
     * The model of the overview page: the cockpit, the overview beside it, the display names of the projects and, for one project, the
     * readiness of its versions.
     */
    public Map<String, Object> pageModel(String project) {
        return buildPageAttributes(consoleOverview(project));
    }

    /**
     * The model and scoped page sessions of the overview page so {@link SessionNames} never loads every session in the
     * ledger when rendering {@code overview.html}.
     */
    public PageModel page(String project) {
        ConsoleOverview console = consoleOverview(project);
        Map<String, Object> model = buildPageAttributes(console);
        List<LedgerSession> sessions = pageSessions == null ? null
                : pageSessions.of(console.attentionItems().stream().map(AttentionService.HydratedItem::owner));
        return new PageModel(model, sessions);
    }

    private Map<String, Object> buildPageAttributes(ConsoleOverview console) {
        Map<String, Object> model = new LinkedHashMap<>();
        model.put("console", console);
        model.put("overview", console.base());
        model.put("projectNames", projectNames(console.base().projects()));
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
        Overview base = overview(project);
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
        List<AttentionService.HydratedItem> hydrated = attention.hydrate(base.attention());
        return new ConsoleOverview(base, hydrated, activeAttention, needsVerification, specsCompleted, tasksCompleted,
                criteriaCompleted, new BoundedTotal(hygieneCount, hygieneAtLeast), activeWork, issuesOpen, specsActive,
                tasksActive, criteriaActive, blockedDisputed, issuesDisputed, specsBlocked, tasksBlocked,
                criteriaNotMet, totalItems, nonZero(s.issuesByStatus()), nonZero(s.issuesBySeverity()),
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
