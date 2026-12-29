// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import org.veridger.application.admin.MilestoneService.Readiness;
import org.veridger.application.admin.MilestoneWorkspaceScreens.ItemsFilter;
import org.veridger.application.admin.MilestoneWorkspaceScreens.ViewChoice;
import org.veridger.application.admin.MilestoneWorkspaceScreens.WorkspaceRequest;
import org.veridger.application.read.Cursors;
import org.veridger.application.tests.TestStandings;
import org.veridger.database.repository.TestScopeDropRepository;
import org.veridger.domain.model.ProjectAttributes;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.MilestoneCaseView;
import org.veridger.domain.value.PageCursor;

/** The tab of a milestone with its test cases, and those that the milestone, or work in it, lost before they were met. */
@Component
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
public class MilestoneCasesTab {

    /** The choice of the test cases that the milestone, or work in it, lost before they were met. */
    public static final String DROPPED_VIEW = "dropped";

    /** A test case that a milestone, or work in it, lost before it was met: what each of them lost it by. */
    public record DroppedCase(String caseId, String title, List<DroppedTestView> drops) {
    }

    /** The test cases of a milestone: whether the project keeps them, whether they keep a milestone from being closed, counts. */
    public record MilestoneTestsView(boolean enabled, boolean gateEnabled, boolean ciCounted, int members, int met, int failed,
            int notRun, int unmet) {
    }

    private final ProjectAttributeService attributes;
    private final TestStandings testStandings;
    private final TestScopeDropRepository testScopeDrops;
    private final Cursors cursors;

    /** Puts the rows and the choices of the tab into the model of the page. */
    void put(Map<String, @Nullable Object> model, WorkspaceRequest request, String project, Readiness milestone,
            MilestoneTestsView tests, List<Readiness> all) {
        long dropped = testScopeDrops.countOfMilestone(milestone.id());
        List<ViewChoice> views = new ArrayList<>(List.of(new ViewChoice(MilestoneCaseView.UNMET.token(), tests.unmet()),
                new ViewChoice(MilestoneCaseView.FAILED.token(), tests.failed()),
                new ViewChoice(MilestoneCaseView.NOT_RUN.token(), tests.notRun()),
                new ViewChoice(MilestoneCaseView.ALL.token(), tests.members())));
        boolean showsDropped = Objects.equals(request.view(), DROPPED_VIEW);
        if (dropped > 0 || showsDropped) {
            // the last choice stays the one of every case
            views.add(views.size() - 1, new ViewChoice(DROPPED_VIEW, dropped));
        }
        model.put("views", views);
        model.put("dropped", dropped);
        model.put("caseSources",
                all.reversed().stream().filter(entry -> !Objects.equals(entry.id(), milestone.id())).toList());
        model.put("linkCasesKey", FormOperationKey.fresh());
        model.put("carryOverKey", FormOperationKey.fresh());
        model.put("unlinkCaseKey", FormOperationKey.fresh());
        model.put("linkableCases", testStandings.linkableCount(project, milestone.id()));
        model.put("carryOverCounts", testStandings.carryOverCounts(project, milestone.id()));
        if (showsDropped) {
            putDroppedCases(model, request, project, milestone.id(), dropped);
            return;
        }
        MilestoneCaseView view = MilestoneWorkspaceScreens.view(request.view(), MilestoneCaseView.UNMET, MilestoneCaseView.values());
        String contains = TestScreens.cleanQuery(request.q());
        ItemsFilter filter = new ItemsFilter(project, milestone.id(), HistoryEntity.TEST_CASE.token(), view.token(), contains);
        String after = cursors.decode(request.cursor(), PageCursor.Kind.MILESTONE_ITEMS, filter).map(Cursors.Position::id)
                .orElse("");
        var found = testStandings.milestoneCases(project, milestone.id(), view, contains, after, MilestoneWorkspaceScreens.PAGE_SIZE);
        long counted = switch (view) {
            case UNMET -> tests.unmet();
            case FAILED -> tests.failed();
            case NOT_RUN -> tests.notRun();
            case ALL -> tests.members();
        };
        model.put("cases", found.cases());
        model.put("caseSummaries", testStandings.summaries(project,
                found.cases().stream().map(TestStandings.MilestoneCase::caseId).toList()));
        // the summary of the milestone holds no count of a searched text
        model.put("total", contains == null ? counted : null);
        model.put("startsOver", after.isEmpty());
        model.put("next", found.next() == null ? null
                : cursors.encode(PageCursor.Kind.MILESTONE_ITEMS, filter, null, found.next()));
        model.put("view", view.token());
    }

    private void putDroppedCases(Map<String, @Nullable Object> model, WorkspaceRequest request, String project,
            String milestoneId, long dropped) {
        String contains = TestScreens.cleanQuery(request.q());
        ItemsFilter filter = new ItemsFilter(project, milestoneId, HistoryEntity.TEST_CASE.token(), DROPPED_VIEW, contains);
        String after = cursors.decode(request.cursor(), PageCursor.Kind.MILESTONE_ITEMS, filter).map(Cursors.Position::id)
                .orElse("");
        List<String> found = testScopeDrops.casePage(milestoneId, contains, after, MilestoneWorkspaceScreens.PAGE_SIZE + 1);
        List<String> page = found.size() > MilestoneWorkspaceScreens.PAGE_SIZE ? found.subList(0, MilestoneWorkspaceScreens.PAGE_SIZE) : found;
        Map<String, List<DroppedTestView>> byCase = testScopeDrops.ofMilestone(milestoneId, page).stream()
                .map(DroppedTestView::of)
                .collect(Collectors.groupingBy(DroppedTestView::caseId, LinkedHashMap::new, Collectors.toList()));
        model.put("droppedCases", byCase.entrySet().stream()
                .map(e -> new DroppedCase(e.getKey(), e.getValue().getFirst().title(), e.getValue())).toList());
        model.put("caseSummaries", testStandings.summaries(project, page));
        model.put("total", contains == null ? dropped : null);
        model.put("startsOver", after.isEmpty());
        model.put("next", found.size() > MilestoneWorkspaceScreens.PAGE_SIZE
                ? cursors.encode(PageCursor.Kind.MILESTONE_ITEMS, filter, null, page.getLast()) : null);
        model.put("view", DROPPED_VIEW);
    }

    /** What the milestone counts of its test cases. */
    MilestoneTestsView tests(String project, String milestoneId) {
        ProjectAttributes attrs = attributes.of(project);
        if (!attrs.testsEnabled()) {
            return new MilestoneTestsView(false, false, false, 0, 0, 0, 0, 0);
        }
        TestStandings.MilestoneCounts counts = testStandings.milestoneCounts(project, milestoneId);
        return new MilestoneTestsView(true, attrs.testGate(), attrs.testCiGate(), counts.members(), counts.met(),
                counts.failed(), counts.notRun(), counts.unmet());
    }
}
