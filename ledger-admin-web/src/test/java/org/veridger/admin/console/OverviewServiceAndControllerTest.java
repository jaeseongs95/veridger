// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.context.support.ResourceBundleMessageSource;
import org.springframework.ui.ExtendedModelMap;
import org.veridger.application.admin.ChoiceLists;
import org.veridger.application.admin.MilestoneService;
import org.veridger.application.admin.PageModel;
import org.veridger.application.admin.PageSessions;
import org.veridger.application.admin.SessionAliasService;
import org.veridger.application.read.AttentionService;
import org.veridger.application.read.AttentionService.AttentionQuery;
import org.veridger.application.read.AttentionService.BoundedCount;
import org.veridger.application.read.AttentionService.HydratedItem;
import org.veridger.application.read.CatalogService.ProjectView;
import org.veridger.application.read.Page;
import org.veridger.application.read.StatsService;
import org.veridger.application.read.StatsService.Stats;
import org.veridger.application.read.StatsService.StatsQuery;
import org.veridger.domain.model.LedgerSession;
import org.veridger.domain.model.LedgerSession.Flag;
import org.veridger.domain.rule.AttentionKind;
import org.veridger.domain.rule.MilestoneReadinessState;
import org.veridger.domain.rule.MilestoneStatus;

/**
 * Verifies {@link OverviewService} (M-2 stats-derived attention counts, empty attention skip, H-1 scoped page sessions)
 * and {@link OverviewController} (scoped page sessions).
 */
class OverviewServiceAndControllerTest {

    private static final Instant NOW = Instant.parse("2026-11-10T00:00:00Z");
    private static final Set<AttentionKind> QUERIED_KINDS = Set.of(
            AttentionKind.OPEN_WITH_DELIVERABLE,
            AttentionKind.RESOLVED_WITHOUT_DELIVERABLE,
            AttentionKind.OPEN_NO_OWNER,
            AttentionKind.RESOLVED_TESTS_WAIVED,
            AttentionKind.RESOLVED_THEN_FAILED,
            AttentionKind.DONE_TESTS_WAIVED,
            AttentionKind.DONE_THEN_FAILED);

    @Test
    @DisplayName("OverviewService derives spec/task attention counts from Stats, skips attention query when all counts are 0, and caps at 1000")
    void overviewDerivesStatsAndSkipsEmptyAttention() {
        McpHealthClient mcp = mock(McpHealthClient.class);
        ChoiceLists choices = mock(ChoiceLists.class);
        MilestoneService milestones = mock(MilestoneService.class);
        StatsService stats = mock(StatsService.class);
        AttentionService attention = mock(AttentionService.class);
        OverviewService service = service(mcp, choices, milestones, stats, attention, mock(PageSessions.class));

        when(mcp.status()).thenReturn(new McpStatus(McpStatus.State.UP, McpStatus.Reason.NONE));
        when(choices.orderedProjects()).thenReturn(
                List.of(new ProjectView("p1", "PRJ", "Title", "Display", 1L)));

        // Case 1: all attention counts are 0 -> attention.attention(...) is NOT called
        Stats zeroStats = new Stats(1, 1, 1, 0, Map.of("OPEN", 1L), Map.of(), Map.of("ACTIVE", 1L),
                Map.of("ACTIVE", 1L), Map.of(), List.of());
        when(stats.stats(new StatsQuery("p1", null))).thenReturn(zeroStats);
        Map<AttentionKind, BoundedCount> zeroIssues = new EnumMap<>(AttentionKind.class);
        zeroIssues.put(AttentionKind.OPEN_WITH_DELIVERABLE, new BoundedCount(0, false));
        zeroIssues.put(AttentionKind.RESOLVED_WITHOUT_DELIVERABLE, new BoundedCount(0, false));
        zeroIssues.put(AttentionKind.OPEN_NO_OWNER, new BoundedCount(0, false));
        when(attention.counts("p1", 1000, QUERIED_KINDS)).thenReturn(zeroIssues);

        OverviewService.Overview empty = service.overview("p1");
        assertThat(empty.attention()).isEmpty();
        assertThat(empty.moreAttention()).isFalse();
        assertThat(empty.attentionCounts()).allSatisfy(c -> {
            assertThat(c.count()).isZero();
            assertThat(c.atLeast()).isFalse();
        });
        verify(attention, never()).attention(any());
        verify(attention, never()).counts("p1", 1000);

        // Case 2: stats > 1000 caps at 1000 with atLeast=true and triggers attention.attention(...)
        Stats largeStats = new Stats(2, 1500, 1200, 0, Map.of("OPEN", 2L), Map.of(),
                Map.of("COMPLETED", 1500L), Map.of("UNKNOWN", 3L, "COMPLETED", 1197L), Map.of(), List.of());
        when(stats.stats(new StatsQuery(null, null))).thenReturn(largeStats);
        Map<AttentionKind, BoundedCount> someIssues = new EnumMap<>(AttentionKind.class);
        someIssues.put(AttentionKind.OPEN_NO_OWNER, new BoundedCount(1, false));
        when(attention.counts(null, 1000, QUERIED_KINDS)).thenReturn(someIssues);
        AttentionService.Item item = new AttentionService.Item("OPEN_NO_OWNER", "issue", "PRJ-I-0001", "p1");
        when(attention.attention(new AttentionQuery(null, null, 25, null)))
                .thenReturn(new Page<>(List.of(item), true, "cur"));

        OverviewService.Overview populated = service.overview("  ");
        assertThat(populated.project()).isNull();
        assertThat(populated.attention()).containsExactly(item);
        assertThat(populated.moreAttention()).isTrue();
        assertThat(populated.attentionCounts()).containsExactly(
                new OverviewService.AttentionCount(AttentionKind.OPEN_WITH_DELIVERABLE, 0, false),
                new OverviewService.AttentionCount(AttentionKind.RESOLVED_WITHOUT_DELIVERABLE, 0, false),
                new OverviewService.AttentionCount(AttentionKind.OPEN_NO_OWNER, 1, false),
                new OverviewService.AttentionCount(AttentionKind.RESOLVED_TESTS_WAIVED, 0, false),
                new OverviewService.AttentionCount(AttentionKind.RESOLVED_THEN_FAILED, 0, false),
                new OverviewService.AttentionCount(AttentionKind.SPEC_COMPLETED_NOT_VERIFIED, 1000, true),
                new OverviewService.AttentionCount(AttentionKind.TASK_UNKNOWN, 3, false),
                new OverviewService.AttentionCount(AttentionKind.DONE_NOT_VERIFIED, 1000, true),
                new OverviewService.AttentionCount(AttentionKind.DONE_TESTS_WAIVED, 0, false),
                new OverviewService.AttentionCount(AttentionKind.DONE_THEN_FAILED, 0, false),
                new OverviewService.AttentionCount(AttentionKind.CRITERION_NOT_MET, 0, false),
                new OverviewService.AttentionCount(AttentionKind.CRITERION_COMPLETED_NOT_VERIFIED, 0, false));
    }

    @Test
    @DisplayName("OverviewService.page and OverviewController populate scoped PageSessions so SessionNames reads no session itself")
    void overviewControllerUsesScopedPageSessions() {
        McpHealthClient mcp = mock(McpHealthClient.class);
        ChoiceLists choices = mock(ChoiceLists.class);
        MilestoneService milestones = mock(MilestoneService.class);
        StatsService stats = mock(StatsService.class);
        AttentionService attention = mock(AttentionService.class);
        PageSessions pageSessions = mock(PageSessions.class);
        SessionAliasService aliasService = mock(SessionAliasService.class);

        when(mcp.status()).thenReturn(new McpStatus(McpStatus.State.NOT_CONFIGURED, McpStatus.Reason.NONE));
        when(choices.orderedProjects()).thenReturn(
                List.of(new ProjectView("p1", "PRJ", "Title", "Display", 1L)));
        when(milestones.readiness("p1", false)).thenReturn(List.of());
        when(stats.stats(new StatsQuery("p1", null))).thenReturn(
                new Stats(1, 0, 0, 0, Map.of("OPEN", 1L), Map.of(), Map.of(), Map.of(), Map.of(), List.of()));
        when(stats.stats(new StatsQuery(null, null))).thenReturn(
                new Stats(1, 0, 0, 0, Map.of("OPEN", 1L), Map.of(), Map.of(), Map.of(), Map.of(), List.of()));
        when(attention.counts(null, 1000, QUERIED_KINDS)).thenReturn(Map.of());
        when(attention.counts("p1", 1000, QUERIED_KINDS))
                .thenReturn(Map.of(AttentionKind.OPEN_NO_OWNER, new BoundedCount(1, false)));
        AttentionService.Item item = new AttentionService.Item("OPEN_NO_OWNER", "issue", "PRJ-I-0001", "p1");
        when(attention.attention(new AttentionQuery("p1", null, 25, null)))
                .thenReturn(new Page<>(List.of(item), false, null));
        HydratedItem hydrated = new HydratedItem("OPEN_NO_OWNER", "issue", "PRJ-I-0001", "p1", "T", "claude:s1", NOW);
        when(attention.hydrate(List.of(item))).thenReturn(List.of(hydrated));
        LedgerSession session = new LedgerSession("claude:s1", 1L, "Worker One", Flag.YES, Flag.NO, 0L, NOW);
        when(pageSessions.of(any())).thenReturn(List.of(session));

        // the page of the service, through the controller and Pages, fills SessionNames, which then reads no session itself
        OverviewService scopedService = service(mcp, choices, milestones, stats, attention, pageSessions);
        PageModel pageModel = scopedService.page("p1");
        assertThat(pageModel.sessions()).containsExactly(session);

        SessionNames sessionNames = new SessionNames(aliasService);
        OverviewController controller = new OverviewController(scopedService, new Pages(sessionNames, new SafeMarkdown()));
        ExtendedModelMap model = new ExtendedModelMap();
        assertThat(controller.page("p1", null, model)).isEqualTo("overview");
        assertThat(model.asMap()).containsKeys("console", "overview", "projectNames", "milestoneReadiness");
        assertThat(sessionNames.label("claude:s1")).isEqualTo("Worker One");
        verifyNoInteractions(aliasService);

        // all projects: no readiness of versions
        ExtendedModelMap allModel = new ExtendedModelMap();
        assertThat(controller.page(null, null, allModel)).isEqualTo("overview");
        assertThat(allModel.asMap()).containsEntry("milestoneReadiness", List.of());
    }

    @Test
    @DisplayName("AWM-07: the overview puts blocked milestones first, then the newest by the order of the project (the highest sort order first, whatever the names), and the cap of six hides the oldest")
    void awm07_overviewOrdersTheNewestFirstByTheOrderOfTheProject() {
        McpHealthClient mcp = mock(McpHealthClient.class);
        ChoiceLists choices = mock(ChoiceLists.class);
        MilestoneService milestones = mock(MilestoneService.class);
        StatsService stats = mock(StatsService.class);
        AttentionService attention = mock(AttentionService.class);
        when(mcp.status()).thenReturn(new McpStatus(McpStatus.State.UP, McpStatus.Reason.NONE));
        when(choices.orderedProjects()).thenReturn(List.of(new ProjectView("p1", "PRJ", "Title", "Display", 1L)));
        when(stats.stats(new StatsQuery("p1", null))).thenReturn(
                new Stats(1, 0, 0, 0, Map.of("OPEN", 1L), Map.of(), Map.of(), Map.of(), Map.of(), List.of()));
        when(attention.counts("p1", 1000, QUERIED_KINDS)).thenReturn(Map.of());
        // sort orders that a name order would contradict: 1.0.10 is newer than 10.0.0 here
        when(milestones.readiness("p1", false)).thenReturn(List.of(ready("9.0.0", 1), ready("1.0.9", 2),
                ready("10.0.0", 3), ready("v1.0.9", 4), blocked(), ready("1.0.10", 6), ready("v1.0.10", 7)));

        Map<String, @Nullable Object> model = service(mcp, choices, milestones, stats, attention, mock(PageSessions.class))
                .page("p1").attributes();

        assertThat((List<?>) model.get("milestoneReadiness")).extracting(m -> ((MilestoneService.Readiness) m).name())
                .containsExactly("b-blocked", "v1.0.10", "1.0.10", "v1.0.9", "10.0.0", "1.0.9");
        assertThat(model).containsEntry("totalActiveMilestones", 7).containsEntry("hiddenMilestoneCount", 1);
    }

    @Test
    @DisplayName("OverviewService defaults blank project to configured defaultProjectId, supports explicit all-projects sentinel without colliding with valid project IDs, filters attentionKind without wasted queries, and serves localized inline attentionDrilldown")
    void overviewDefaultProjectAllTokenAndInlineAttentionDrilldown() {
        McpHealthClient mcp = mock(McpHealthClient.class);
        ChoiceLists choices = mock(ChoiceLists.class);
        MilestoneService milestones = mock(MilestoneService.class);
        StatsService stats = mock(StatsService.class);
        AttentionService attention = mock(AttentionService.class);
        PageSessions pageSessions = mock(PageSessions.class);
        SessionAliasService aliasService = mock(SessionAliasService.class);

        ResourceBundleMessageSource bundle = new ResourceBundleMessageSource();
        bundle.setBasename("messages/admin");
        bundle.setDefaultEncoding("UTF-8");
        Labels labels = new Labels(bundle, choices);
        Links links = new Links();
        SessionNames sessionNames = new SessionNames(aliasService);

        OverviewService service = new OverviewService(mcp, choices, milestones, stats, attention, pageSessions,
                labels, links, sessionNames, bundle);

        when(mcp.status()).thenReturn(new McpStatus(McpStatus.State.UP, McpStatus.Reason.NONE));
        ProjectView p1 = new ProjectView("p1", "P1", "Primary Project", "Primary Project", true, 1L, true, Map.of(),
                false, false, 0L, null, "NONE", true);
        when(choices.orderedProjects()).thenReturn(List.of(p1));
        when(choices.defaultProjectId()).thenReturn("p1");
        when(milestones.readiness("p1", false)).thenReturn(List.of());
        when(stats.stats(new StatsQuery("p1", null))).thenReturn(
                new Stats(2, 0, 0, 0, Map.of("OPEN", 2L), Map.of(), Map.of(), Map.of(), Map.of(), List.of()));
        when(stats.stats(new StatsQuery(null, null))).thenReturn(
                new Stats(2, 0, 0, 0, Map.of("OPEN", 2L), Map.of(), Map.of(), Map.of(), Map.of(), List.of()));
        when(attention.counts("p1", 1000, QUERIED_KINDS))
                .thenReturn(Map.of(AttentionKind.OPEN_NO_OWNER, new BoundedCount(1, false)));
        when(attention.counts(null, 1000, QUERIED_KINDS))
                .thenReturn(Map.of(AttentionKind.OPEN_NO_OWNER, new BoundedCount(1, false)));
        AttentionService.Item item = new AttentionService.Item("OPEN_NO_OWNER", "issue", "P1-I-0001", "p1");
        HydratedItem hydrated = new HydratedItem("OPEN_NO_OWNER", "issue", "P1-I-0001", "p1",
                "Unassigned bug", "codex:worker", NOW);
        when(attention.attention(new AttentionQuery("p1", null, 25, null)))
                .thenReturn(new Page<>(List.of(item), false, null));
        when(attention.attention(new AttentionQuery("p1", "OPEN_NO_OWNER", 200, null)))
                .thenReturn(new Page<>(List.of(item), false, null));
        when(attention.attention(new AttentionQuery(null, null, 25, null)))
                .thenReturn(new Page<>(List.of(item), false, null));
        when(attention.hydrate(List.of(item))).thenReturn(List.of(hydrated));
        when(pageSessions.of(any())).thenReturn(List.of(
                new LedgerSession("codex:worker", 1L, "Worker Alpha", Flag.YES, Flag.NO, 0L, NOW)));

        try {
            LocaleContextHolder.setLocale(Locale.KOREAN);

            // Blank project resolves to defaultProjectId ("p1")
            PageModel defaultPage = service.page(null, null);
            OverviewService.Overview ovDefault = Objects.requireNonNull(
                    (OverviewService.Overview) defaultPage.attributes().get("overview"));
            assertThat(ovDefault.project()).isEqualTo("p1");
            assertThat(defaultPage.attributes()).containsEntry("defaultProjectId", "p1")
                    .containsEntry("allProjectsToken", OverviewService.ALL_PROJECTS);

            // Explicit ALL_PROJECTS ("*") overrides defaultProjectId to show all projects
            assertThat(OverviewService.ALL_PROJECTS).isEqualTo("*");
            PageModel allPage = service.page(OverviewService.ALL_PROJECTS, null);
            OverviewService.Overview ovAll = Objects.requireNonNull(
                    (OverviewService.Overview) allPage.attributes().get("overview"));
            assertThat(ovAll.project()).isNull();

            // A valid ProjectId named "__all__" is treated as a real project, not coerced to all-projects
            when(stats.stats(new StatsQuery("__all__", null))).thenReturn(
                    new Stats(0, 0, 0, 0, Map.of(), Map.of(), Map.of(), Map.of(), Map.of(), List.of()));
            when(attention.counts("__all__", 1000, QUERIED_KINDS)).thenReturn(Map.of());
            assertThat(service.overview("__all__").project()).isEqualTo("__all__");

            // No-JS fallback with attentionKind filters displayed items inline without wasting a top-25 query
            org.mockito.Mockito.clearInvocations(attention, choices);
            PageModel filteredPage = service.page("p1", "OPEN_NO_OWNER");
            assertThat(filteredPage.attributes()).containsEntry("selectedAttentionKind", "OPEN_NO_OWNER");
            assertThat((String) filteredPage.attributes().get("selectedAttentionAllHref"))
                    .isEqualTo("/issues?project=p1&attention=OPEN_NO_OWNER");
            verify(attention, never()).attention(new AttentionQuery("p1", null, 25, null));
            verify(choices, org.mockito.Mockito.times(1)).orderedProjects();
            verify(choices, never()).defaultProjectId();

            // Inline JSON drilldown returns localized labels, hrefs, and session alias
            OverviewService.AttentionDrilldown drilldown = service.attentionDrilldown(null, "OPEN_NO_OWNER");
            assertThat(drilldown.project()).isEqualTo("p1");
            assertThat(drilldown.kind()).isEqualTo("OPEN_NO_OWNER");
            assertThat(drilldown.kindLabel()).isEqualTo("담당 없는 열린 이슈");
            assertThat(drilldown.allHref()).isEqualTo("/issues?project=p1&attention=OPEN_NO_OWNER");
            assertThat(drilldown.items()).hasSize(1);
            OverviewService.AttentionRow row = drilldown.items().getFirst();
            assertThat(row.itemHref()).isEqualTo("/issues/P1-I-0001");
            assertThat(row.entityLabel()).isEqualTo("이슈");
            assertThat(row.ownerLabel()).isEqualTo("Worker Alpha");
            assertThat(row.projectName()).isEqualTo("Primary Project");

            // Unknown or blank kind falls back to combined top-25 queue
            OverviewService.AttentionDrilldown fallback = service.attentionDrilldown(OverviewService.ALL_PROJECTS, "NO_SUCH");
            assertThat(fallback.project()).isNull();
            assertThat(fallback.kind()).isNull();
            assertThat(fallback.allHref()).isNull();
            assertThat(fallback.items()).hasSize(1);
        } finally {
            LocaleContextHolder.resetLocaleContext();
        }
    }

    @Test
    @DisplayName("OverviewService and OverviewController refuse to be made without any of their collaborators")
    void overviewRefusesAMissingCollaborator() {
        McpHealthClient mcp = mock(McpHealthClient.class);
        ChoiceLists choices = mock(ChoiceLists.class);
        MilestoneService milestones = mock(MilestoneService.class);
        StatsService stats = mock(StatsService.class);
        AttentionService attention = mock(AttentionService.class);
        PageSessions pageSessions = mock(PageSessions.class);
        ResourceBundleMessageSource bundle = new ResourceBundleMessageSource();
        Labels labels = new Labels(bundle, choices);
        Links links = new Links();
        SessionNames names = new SessionNames(mock(SessionAliasService.class));

        assertThatThrownBy(() -> new OverviewService(null, choices, milestones, stats, attention, pageSessions, labels,
                links, names, bundle)).isInstanceOf(NullPointerException.class).hasMessage("mcp");
        assertThatThrownBy(() -> new OverviewService(mcp, null, milestones, stats, attention, pageSessions, labels,
                links, names, bundle)).isInstanceOf(NullPointerException.class).hasMessage("choices");
        assertThatThrownBy(() -> new OverviewService(mcp, choices, null, stats, attention, pageSessions, labels,
                links, names, bundle)).isInstanceOf(NullPointerException.class).hasMessage("milestones");
        assertThatThrownBy(() -> new OverviewService(mcp, choices, milestones, null, attention, pageSessions, labels,
                links, names, bundle)).isInstanceOf(NullPointerException.class).hasMessage("stats");
        assertThatThrownBy(() -> new OverviewService(mcp, choices, milestones, stats, null, pageSessions, labels,
                links, names, bundle)).isInstanceOf(NullPointerException.class).hasMessage("attention");
        assertThatThrownBy(() -> new OverviewService(mcp, choices, milestones, stats, attention, null, labels,
                links, names, bundle)).isInstanceOf(NullPointerException.class).hasMessage("pageSessions");
        assertThatThrownBy(() -> new OverviewService(mcp, choices, milestones, stats, attention, pageSessions, null,
                links, names, bundle)).isInstanceOf(NullPointerException.class).hasMessage("labels");
        assertThatThrownBy(() -> new OverviewService(mcp, choices, milestones, stats, attention, pageSessions, labels,
                null, names, bundle)).isInstanceOf(NullPointerException.class).hasMessage("links");
        assertThatThrownBy(() -> new OverviewService(mcp, choices, milestones, stats, attention, pageSessions, labels,
                links, null, bundle)).isInstanceOf(NullPointerException.class).hasMessage("sessionNames");
        assertThatThrownBy(() -> new OverviewService(mcp, choices, milestones, stats, attention, pageSessions, labels,
                links, names, null)).isInstanceOf(NullPointerException.class).hasMessage("messages");

        OverviewService service = new OverviewService(mcp, choices, milestones, stats, attention, pageSessions, labels,
                links, names, bundle);
        Pages pages = new Pages(names, new SafeMarkdown());
        assertThatThrownBy(() -> new OverviewController(null, pages))
                .isInstanceOf(NullPointerException.class).hasMessage("overview");
        assertThatThrownBy(() -> new OverviewController(service, null))
                .isInstanceOf(NullPointerException.class).hasMessage("pages");
    }

    /** The service with real labels, links and names over the message bundles of the admin web. */
    private static OverviewService service(McpHealthClient mcp, ChoiceLists choices, MilestoneService milestones,
            StatsService stats, AttentionService attention, PageSessions pageSessions) {
        ResourceBundleMessageSource bundle = new ResourceBundleMessageSource();
        bundle.setBasename("messages/admin");
        bundle.setDefaultEncoding("UTF-8");
        return new OverviewService(mcp, choices, milestones, stats, attention, pageSessions, new Labels(bundle, choices),
                new Links(), new SessionNames(mock(SessionAliasService.class)), bundle);
    }

    private static MilestoneService.Readiness ready(String name, long sortOrder) {
        return new MilestoneService.Readiness(name, name, null, MilestoneStatus.ACTIVE, 0, 1, 0, 0, 0, 0, 0, 0, 0, 0, 0,
                MilestoneReadinessState.READY_TO_CLOSE, sortOrder);
    }

    private static MilestoneService.Readiness blocked() {
        return new MilestoneService.Readiness("b-blocked", "b-blocked", null, MilestoneStatus.ACTIVE, 1, 1, 0, 0, 0, 0, 0, 0, 0, 0, 0,
                MilestoneReadinessState.BLOCKED, 5);
    }
}
