// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.veridger.application.admin.MilestoneCasesTab.MilestoneTestsView;
import org.veridger.application.admin.MilestoneService.ItemForm;
import org.veridger.application.admin.MilestoneService.LinkCandidate;
import org.veridger.application.admin.MilestoneService.ReadMilestone;
import org.veridger.application.admin.MilestoneService.Readiness;
import org.veridger.application.admin.TestRunScreens.RunItemView;
import org.veridger.application.admin.TestRunScreens.RunListRequest;
import org.veridger.application.read.CatalogService.CodeView;
import org.veridger.application.read.Cursors;
import org.veridger.application.read.Page;
import org.veridger.application.tests.MilestoneItemTests;
import org.veridger.application.tests.PageReads;
import org.veridger.application.write.ConsoleTestCaseOperation.BulkLinkResult;
import org.veridger.application.write.ConsoleTestService;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.LookupException;
import org.veridger.domain.model.ProjectAttributes;
import org.veridger.domain.rule.CodeGroup;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.MilestoneCaseView;
import org.veridger.domain.rule.MilestoneItemView;
import org.veridger.domain.rule.MilestoneStatus;
import org.veridger.domain.rule.TestRunSource;
import org.veridger.domain.rule.TestRunState;
import org.veridger.domain.value.OwnerIdentity;
import org.veridger.domain.value.PageCursor;
import org.veridger.domain.value.Token;
import org.veridger.domain.value.Tokens;
import org.veridger.domain.value.VisibleText;

/**
 * Screen application service for one milestone ({@code /milestones/workspace}): how far it is, and its issues, tasks,
 * specifications, test cases and test runs, one kind on a page.
 */
@Service
@Transactional
@RequiredArgsConstructor
public class MilestoneWorkspaceScreens {

    /** The kinds of rows of a milestone, in tab order. */
    private static final List<HistoryEntity> KINDS = List.of(HistoryEntity.ISSUE, HistoryEntity.TASK, HistoryEntity.SPEC,
            HistoryEntity.TEST_CASE, HistoryEntity.TEST_RUN);

    private static final int MAX_CANDIDATES = 20;

    /**
     * What a page of a milestone shows: the kind of its rows (null: issues), which of them ({@code view}: a
     * {@link MilestoneItemView} or, for test cases, a {@link MilestoneCaseView} or {@code dropped}; null: the ones still to be
     * done), a text in their id or title, for test runs their state and source, where the page starts and its rows.
     */
    public record WorkspaceRequest(String project, String milestoneId, @Nullable String kind,
            @Nullable String view, @Nullable String q, @Nullable List<String> runState, @Nullable List<String> runSource,
                    @Nullable String cursor,
            int limit) {
    }

    /** One tab: the token of its kind and how many rows the milestone has of it. */
    public record TabView(String kind, long count) {
    }

    /** One choice of what a tab shows: its token and how many rows that is. */
    public record ViewChoice(String token, long count) {
    }

    /** How many test cases an action linked to the milestone, and how many were linked to it already. */
    public record CasesLinked(int linkedCount, int skippedCount) {
    }

    /** What makes a cursor of the items of a milestone fit only the page it was made for. */
    record ItemsFilter(String project, String milestoneId, String kind, String view, @Nullable String contains) {
    }

    private final ChoiceLists choices;
    private final MilestoneService milestones;
    private final MilestoneCasesTab casesTab;
    private final MilestoneItemTests itemTests;
    private final TestRunScreens runScreens;
    private final MilestoneReleaseChecks releaseChecks;
    private final ConsoleTestService consoleTests;
    private final ProjectAttributeService attributes;
    private final Cursors cursors;

    @Transactional(readOnly = true)
    public PageModel page(WorkspaceRequest request) {
        return PageModel.of(model(request));
    }

    /** The items of the project that may be linked: those whose id or title contains the text, and none for an empty text. */
    @Transactional(readOnly = true)
    public List<LinkCandidate> linkCandidates(String project, String milestoneId, @Nullable String kind, @Nullable String q) {
        String contains = TestScreens.cleanQuery(q);
        return contains == null ? List.of()
                : milestones.linkCandidates(project, milestoneId, itemKind(kind), contains, MAX_CANDIDATES);
    }

    public boolean changeStatus(WorkspaceRequest shown, @Nullable Long version, String status, OwnerIdentity actor,
            FailurePage<PageModel> failure) {
        failure.show(() -> page(shown));
        MilestoneStatus target = Tokens.parseName("status", status, MilestoneStatus.values());
        return milestones.changeStatus(shown.project(), new ReadMilestone(shown.milestoneId(), version), target, actor);
    }

    /**
     * Renames the milestone or changes its description; a refusal shows the page with what was typed and the version it was typed
     * for ({@code input}).
     */
    public void update(WorkspaceRequest shown, @Nullable Long version, @Nullable String name, @Nullable String description, Object input,
            FailurePage<PageModel> failure) {
        failure.show(() -> refused(shown, "editForm", input));
        milestones.update(shown.project(), new ReadMilestone(shown.milestoneId(), version), name, description);
    }

    public void createItem(OwnerIdentity owner, WorkspaceRequest shown, ItemForm form, FailurePage<PageModel> failure) {
        failure.show(() -> {
            PageModel page = refused(shown, "form", form);
            page.attributes().put("operationKey", FormOperationKey.forForm(form.operationKey()));
            return page;
        });
        HistoryEntity kind = itemKind(shown.kind());
        FormOperationKey.required(form.operationKey());
        milestones.createItem(owner, shown.project(), shown.milestoneId(), kind, form);
    }

    public void changeItemLink(WorkspaceRequest shown, @Nullable String itemId, boolean remove, FailurePage<PageModel> failure) {
        failure.show(() -> remove ? page(shown) : refused(shown, "itemId", Objects.requireNonNullElse(itemId, "")));
        milestones.changeItemLink(shown.project(), shown.milestoneId(), itemKind(shown.kind()), itemId, !remove);
    }

    /** Takes one test case out of the milestone. */
    public void unlinkCase(OwnerIdentity owner, WorkspaceRequest shown, @Nullable String caseId,
            @Nullable String operationKey, FailurePage<PageModel> failure) {
        failure.show(() -> page(shown));
        consoleTests.changeCaseMilestone(owner, caseId, shown.milestoneId(), true, FormOperationKey.required(operationKey));
    }

    /** Links every active test case of the project to the milestone. */
    public CasesLinked linkAllCases(OwnerIdentity owner, WorkspaceRequest shown, @Nullable String operationKey,
            FailurePage<PageModel> failure) {
        showCaseForms(shown, "linkCasesKey", operationKey, failure);
        return linked(consoleTests.bulkLinkActiveCases(owner, shown.project(), shown.milestoneId(),
                FormOperationKey.required(operationKey)));
    }

    /** Links the active test cases of another milestone of the project to the milestone. */
    public CasesLinked carryOverCases(OwnerIdentity owner, WorkspaceRequest shown, String fromMilestoneId,
            @Nullable String operationKey, FailurePage<PageModel> failure) {
        showCaseForms(shown, "carryOverKey", operationKey, failure);
        return linked(consoleTests.carryOverCases(owner, shown.project(), fromMilestoneId, shown.milestoneId(),
                FormOperationKey.required(operationKey)));
    }

    private static CasesLinked linked(BulkLinkResult result) {
        return new CasesLinked(result.linkedCount(), result.skippedCount());
    }

    /** A refusal shows the milestone again; the refused form keeps the key it sent. */
    private void showCaseForms(WorkspaceRequest shown, String keyName, @Nullable String operationKey,
            FailurePage<PageModel> failure) {
        failure.show(() -> {
            PageModel page = page(shown);
            page.attributes().put(keyName, FormOperationKey.forForm(operationKey));
            return page;
        });
    }

    /** The page with the dialog of a refused form open: what was typed under {@code name}, and the reason inside the dialog. */
    private PageModel refused(WorkspaceRequest shown, String name, Object input) {
        Map<String, @Nullable Object> model = model(shown);
        model.put(name, input);
        model.put("dialogRefused", true);
        return PageModel.of(model);
    }

    private Map<String, @Nullable Object> model(WorkspaceRequest request) {
        String project = request.project();
        String milestoneId = request.milestoneId();
        MilestoneService.Listing listing = milestones.listing(project, entry -> Objects.equals(entry.id(), milestoneId));
        Readiness milestone = listing.readiness().stream().findFirst()
                .orElseThrow(() -> new LookupException(LookupCode.NOT_FOUND, List.of("milestone", milestoneId)));
        // read once and handed down to every part of the page
        ProjectAttributes attrs = attributes.of(project);
        PageReads reads = PageReads.of(attrs);
        MilestoneTestsView tests = casesTab.tests(project, milestone.id(), attrs);
        HistoryEntity kind = kind(request.kind());
        if (!tests.enabled() && (kind == HistoryEntity.TEST_CASE || kind == HistoryEntity.TEST_RUN)) {
            // the project keeps no tests (any more), so it has no such tab
            kind = KINDS.getFirst();
        }
        Map<String, @Nullable Object> model = new LinkedHashMap<>();
        model.put("project", project);
        model.put("projectName", choices.projectName(project));
        model.put("milestone", milestone);
        model.put("tests", tests);
        model.put("itemTests", itemTests.of(project, milestone.id(), attrs));
        releaseChecks.put(model, project, milestone.id(), tests.enabled(), listing.coverage().get(milestone.id()),
                reads);
        model.put("kind", kind.token());
        model.put("tabs", tabs(project, milestone, tests));
        model.put("q", TestScreens.cleanQuery(request.q()));
        model.put("operationKey", FormOperationKey.fresh());
        switch (kind) {
            case TEST_CASE -> casesTab.put(model, request, project, milestone, tests, listing.all(), attrs);
            case TEST_RUN -> putRuns(model, request, project, milestone);
            default -> putItems(model, request, project, milestone, kind);
        }
        return model;
    }

    private List<TabView> tabs(String project, Readiness milestone, MilestoneTestsView tests) {
        List<TabView> tabs = new ArrayList<>();
        tabs.add(new TabView(HistoryEntity.ISSUE.token(), milestone.totalIssues()));
        tabs.add(new TabView(HistoryEntity.TASK.token(), milestone.totalTasks()));
        tabs.add(new TabView(HistoryEntity.SPEC.token(), milestone.totalSpecs()));
        if (tests.enabled()) {
            tabs.add(new TabView(HistoryEntity.TEST_CASE.token(), tests.members()));
            tabs.add(new TabView(HistoryEntity.TEST_RUN.token(), runScreens.milestoneRunCount(project, milestone.id())));
        }
        return tabs;
    }

    private void putItems(Map<String, @Nullable Object> model, WorkspaceRequest request, String project, Readiness milestone,
            HistoryEntity kind) {
        MilestoneItemView view = view(request.view(), MilestoneItemView.OPEN, MilestoneItemView.values());
        String contains = TestScreens.cleanQuery(request.q());
        ItemsFilter filter = new ItemsFilter(project, milestone.id(), kind.token(), view.token(), contains);
        long skipped = cursors.decode(request.cursor(), PageCursor.Kind.MILESTONE_ITEMS, filter)
                .map(Cursors.Position::number).orElse(0L);
        var found = milestones.items(project, milestone.id(), kind, view, contains, skipped, request.limit());
        if (found.items().isEmpty() && skipped > 0) {
            // the last rows of the page were taken away: the list starts over instead of saying that nothing is left
            skipped = 0;
            found = milestones.items(project, milestone.id(), kind, view, contains, skipped, request.limit());
        }
        long through = skipped + found.items().size();
        model.put("items", found.items());
        model.put("total", found.total());
        model.put("startsOver", skipped == 0);
        model.put("next", through < found.total()
                ? cursors.encode(PageCursor.Kind.MILESTONE_ITEMS, filter, null, Long.toString(through)) : null);
        model.put("view", view.token());
        model.put("views", itemViews(milestone, kind));
        if (kind == HistoryEntity.ISSUE) {
            List<CodeView> codes = choices.activeCodes();
            model.put("categories", ChoiceLists.ofGroup(codes, CodeGroup.ISSUE_CATEGORY));
            model.put("severities", ChoiceLists.ofGroup(codes, CodeGroup.ISSUE_SEVERITY));
        }
    }

    /** The choices of a tab of items; the one of the unverified items only where there are any. */
    private static List<ViewChoice> itemViews(Readiness m, HistoryEntity kind) {
        return switch (kind) {
            case ISSUE -> itemViews(m.openIssues(), m.unverifiedIssues(), m.totalIssues());
            case TASK -> itemViews(m.openTasks(), m.unverifiedTasks(), m.totalTasks());
            default -> itemViews(m.openSpecs(), m.unverifiedSpecs(), m.totalSpecs());
        };
    }

    private static List<ViewChoice> itemViews(long open, long unverified, long total) {
        ViewChoice openItems = new ViewChoice(MilestoneItemView.OPEN.token(), open);
        ViewChoice allItems = new ViewChoice(MilestoneItemView.ALL.token(), total);
        return unverified == 0 ? List.of(openItems, allItems)
                : List.of(openItems, new ViewChoice(MilestoneItemView.UNVERIFIED.token(), unverified), allItems);
    }

    private void putRuns(Map<String, @Nullable Object> model, WorkspaceRequest request, String project, Readiness milestone) {
        Page<RunItemView> found = runScreens.milestoneRuns(new RunListRequest(project, milestone.id(), request.runState(),
                request.runSource(), request.limit(), request.cursor()));
        model.put("runs", found.items());
        model.put("coverage", runScreens.milestoneCoverage(project, milestone.id()));
        model.put("total", found.matchingCount());
        model.put("startsOver", VisibleText.token(request.cursor()).isEmpty());
        model.put("next", found.nextCursor());
        model.put("runStates", List.of(TestRunState.values()));
        model.put("runSources", List.of(TestRunSource.values()));
    }

    private static HistoryEntity kind(@Nullable String token) {
        return VisibleText.token(token).isEmpty() ? KINDS.getFirst()
                : Tokens.parse("kind", token, KINDS.toArray(HistoryEntity[]::new));
    }

    /** The kind of an item that is made in or linked to a milestone: not a test case or a test run. */
    private static HistoryEntity itemKind(@Nullable String token) {
        return Tokens.parse("kind", token, KINDS.subList(0, KINDS.indexOf(HistoryEntity.TEST_CASE)).toArray(HistoryEntity[]::new));
    }

    static <T extends Enum<T> & Token> T view(@Nullable String token, T usual, T[] values) {
        return VisibleText.token(token).isEmpty() ? usual : Tokens.parse("view", token, values);
    }
}
