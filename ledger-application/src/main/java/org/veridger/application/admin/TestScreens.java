// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.veridger.application.admin.ChoiceLists.ProjectChoice;
import org.veridger.application.admin.TestCaseViews.CaseItemView;
import org.veridger.application.read.CatalogService.ProjectView;
import org.veridger.application.read.Cursors;
import org.veridger.application.read.Page;
import org.veridger.application.write.ConsoleTestService;
import org.veridger.database.repository.LinkedTestRepository;
import org.veridger.database.repository.TestCaseRepository;
import org.veridger.database.repository.TestTagRepository;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.LedgerSession;
import org.veridger.domain.rule.CodeGroup;
import org.veridger.domain.rule.TestCasePriority;
import org.veridger.domain.rule.TestCaseState;
import org.veridger.domain.rule.TestTagState;
import org.veridger.domain.value.OwnerIdentity;
import org.veridger.domain.value.PageCursor;
import org.veridger.domain.value.TestCaseText;
import org.veridger.domain.value.Tokens;
import org.veridger.domain.value.VisibleText;

/**
 * Screen application service for the "Tests" console tabs: project-owned test cases
 * ({@code /tests}, {@code /tests/{id}}, {@code /tests/new}), their tags (a dialog of {@code /tests}), and one test run
 * ({@code /tests/runs/{id}}).
 */
@Service
@Transactional
@RequiredArgsConstructor
public class TestScreens {

    private static final int MAX_QUERY_LEN = 200;
    /** A milestone id that a page address carries is cut here; an id is far shorter, so a cut one names no milestone. */
    private static final int MAX_FILTER_ID = 200;

    /** Request parameters for {@code GET /tests}. */
    public record CaseListRequest(@Nullable String project, @Nullable String milestoneId, @Nullable String kind,
            @Nullable String state, @Nullable String priority, @Nullable String tag, boolean withoutTest,
            @Nullable String q, int limit, @Nullable String cursor, boolean unlinked) {

        /** A request without the filter of the cases that no record links. */
        public CaseListRequest(@Nullable String project, @Nullable String milestoneId, @Nullable String kind,
                @Nullable String state, @Nullable String priority, @Nullable String tag, boolean withoutTest,
                @Nullable String q, int limit, @Nullable String cursor) {
            this(project, milestoneId, kind, state, priority, tag, withoutTest, q, limit, cursor, false);
        }
    }

    /** Submitted form values for {@code POST /tests/tags}: a tag to make. */
    public record NewTagForm(@Nullable String project, @Nullable String code, @Nullable String name,
            @Nullable String operationKey) {
    }

    /** Submitted form values for {@code POST /tests/tags/rename}: another name for a tag. */
    public record RenameTagForm(@Nullable String project, @Nullable String code, @Nullable String name,
            @Nullable Long expectedVersion, @Nullable String operationKey) {
    }

    /** Submitted form values for {@code POST /tests/tags/state}: a tag to retire or to bring back. */
    public record TagStateForm(@Nullable String project, @Nullable String code, @Nullable String state,
            @Nullable Long expectedVersion, @Nullable String operationKey) {
    }

    /** One tag row; a form of the row sends the operation key that is its own. */
    public record TagView(String code, String name, String state, long version, String renameOperationKey,
            String stateOperationKey) {
    }

    /** What the form to make a tag shows, and whether the project had a tag of the code or of the name when it was refused. */
    public record NewTagView(@Nullable String code, @Nullable String name, String operationKey, boolean failed,
            boolean codeTaken, boolean nameTaken) {
    }

    /** The refused form to rename a tag: the name as typed, and whether another tag of the project had it. */
    public record RenameTagView(@Nullable String code, @Nullable String name, String operationKey, boolean nameTaken) {
    }

    /** Screen result wrapper for a list view whose paging links are built by {@code TestPages}. */
    public record ListView<T>(ProjectChoice choice, boolean testsEnabled, Map<String, @Nullable Object> data,
            Page<T> page, List<LedgerSession> sessions) {
    }

    /** What a cursor of these lists belongs to: the list and what narrows it, so a cursor of another list or filter is refused. */
    private record FilterKey(String list, Object filter) {
    }

    private record CasesFilter(String project, TestCaseRepository.CaseFilter filter) {
    }

    private final ChoiceLists choices;
    private final MilestoneService milestones;
    private final TestCaseRepository caseRepo;
    private final TestCaseViews caseViews;
    private final TestTagRepository testTags;
    private final Cursors cursors;
    private final PageSessions pageSessions;
    private final ConsoleTestService consoleTests;

    /** Catalog list ({@code GET /tests}). */
    @Transactional(readOnly = true)
    public ListView<CaseItemView> cases(CaseListRequest req) {
        return casesView(req, null, null);
    }

    /** The list with its dialog of the tags, which shows a refused form again. */
    private ListView<CaseItemView> casesView(CaseListRequest req, @Nullable NewTagForm failedNew,
            @Nullable RenameTagForm failedRename) {
        return listPage(req.project(), head -> {
            putTags(head, failedNew, failedRename);
            return casesPage(req, head);
        });
    }

    private ListView<CaseItemView> casesPage(CaseListRequest req, ListHead head) {
        String project = head.project();
        Map<String, @Nullable Object> data = head.data();
        Map<String, String> milestoneNames = head.milestoneNames();
        String milestoneId = cleanOptional(req.milestoneId());
        String caseKind = parseKindFilter(req.kind());
        TestCaseState state = parseCaseState(req.state());
        TestCasePriority priority = parsePriority(req.priority());
        String q = cleanQuery(req.q());

        TestCaseRepository.CaseFilter filter = new TestCaseRepository.CaseFilter(milestoneId, caseKind, state, priority,
                null, cleanOptional(req.tag()), req.withoutTest(), q, req.unlinked());
        FilterKey key = new FilterKey("cases", new CasesFilter(project, filter));
        long afterNo = cursors.decode(req.cursor(), PageCursor.Kind.TESTS, key).map(Cursors.Position::number)
                .orElse(0L);
        List<TestCaseRepository.Case> found = caseRepo.casePage(project, filter, afterNo, req.limit() + 1);
        boolean truncated = found.size() > req.limit();
        List<TestCaseRepository.Case> slice = truncated ? found.subList(0, req.limit()) : found;
        List<String> ids = TestCaseRepository.ids(slice);
        Map<String, List<TestCaseRepository.CaseMilestone>> msByCase = caseRepo.milestonesByCases(project, ids);
        Map<String, LinkedTestRepository.LinkedTest> testByCase = caseViews.testsOf(project, ids);
        Map<String, List<TestTagRepository.Tag>> tagsByCase = caseViews.tagsOf(project, ids);
        // the names are in the order of the project, the newest milestone first
        List<String> newestFirst = List.copyOf(milestoneNames.keySet());
        Comparator<TestCaseRepository.CaseMilestone> byAge = Comparator.comparingInt(m -> newestFirst.indexOf(m.milestoneId()));
        List<CaseItemView> items = slice.stream()
                .map(c -> TestCaseViews.caseView(c,
                        msByCase.getOrDefault(c.id(), List.of()).stream().sorted(byAge).toList(), milestoneNames,
                        testByCase.get(c.id()), tagsByCase.getOrDefault(c.id(), List.of())))
                .toList();
        String next = truncated ? cursors.encode(PageCursor.Kind.TESTS, key, null,
                Long.toString(slice.getLast().caseNo())) : null;

        data.put("caseKinds", choices.codes(CodeGroup.TEST_CASE_KIND));
        data.put("caseStates", Tokens.allowed(TestCaseState.values()));
        data.put("priorities", List.of(TestCasePriority.values()));
        return new ListView<>(head.choice(), true, data, new Page<>(items, truncated, next),
                pageSessions.of(items.stream().map(CaseItemView::createdBy)));
    }

    /** Makes a tag from the dialog of the tags; answers its code. */
    public String createTag(OwnerIdentity owner, NewTagForm form, CaseListRequest shown,
            FailurePage<ListView<CaseItemView>> failure) {
        failure.show(() -> casesView(shown, form, null));
        return consoleTests.createTag(owner, form.project(), form.code(), form.name(),
                FormOperationKey.required(form.operationKey())).code();
    }

    /** Renames a tag from the dialog of the tags; answers its code. */
    public String renameTag(OwnerIdentity owner, RenameTagForm form, CaseListRequest shown,
            FailurePage<ListView<CaseItemView>> failure) {
        failure.show(() -> casesView(shown, null, form));
        return consoleTests.renameTag(owner, form.project(), form.code(), form.name(), form.expectedVersion(),
                FormOperationKey.required(form.operationKey())).code();
    }

    /** Retires a tag, or brings it back, from the dialog of the tags; answers the state it has now. */
    public TestTagState changeTagState(OwnerIdentity owner, TagStateForm form, CaseListRequest shown,
            FailurePage<ListView<CaseItemView>> failure) {
        failure.show(() -> casesView(shown, null, null));
        TestTagState state = Tokens.parse("state", form.state(), TestTagState.values());
        consoleTests.changeTagState(owner, form.project(), form.code(), state, form.expectedVersion(),
                FormOperationKey.required(form.operationKey()));
        return state;
    }

    /** The tags of the project in the order of their code, and what the forms of their dialog show. */
    private void putTags(ListHead head, @Nullable NewTagForm failedNew, @Nullable RenameTagForm failedRename) {
        String project = head.project();
        Map<String, @Nullable Object> data = head.data();
        data.put("tags", testTags.all(project).stream().map(tag -> new TagView(tag.code(), tag.name(),
                tag.state().token(), tag.version(), FormOperationKey.fresh(), FormOperationKey.fresh())).toList());
        data.put("newTag", failedNew == null
                ? new NewTagView(null, null, FormOperationKey.fresh(), false, false, false)
                : new NewTagView(failedNew.code(), failedNew.name(), FormOperationKey.forForm(failedNew.operationKey()),
                        true, hasTagOfCode(project, failedNew.code()), hasTagOfName(project, failedNew.name(), null)));
        data.put("renameTag", failedRename == null ? null
                : new RenameTagView(failedRename.code(), failedRename.name(),
                        FormOperationKey.forForm(failedRename.operationKey()),
                        hasTagOfName(project, failedRename.name(), failedRename.code())));
    }

    private boolean hasTagOfCode(String project, @Nullable String code) {
        return code != null && testTags.find(project, code).isPresent();
    }

    private boolean hasTagOfName(String project, @Nullable String name, @Nullable String exceptCode) {
        return name != null && testTags.findByName(project, name)
                .filter(tag -> !Objects.equals(tag.code(), exceptCode)).isPresent();
    }

    /**
     * What every list page of the tests starts with: the chosen project, the names of its milestones, and the page data with
     * the navigation and the milestones.
     */
    private record ListHead(ProjectChoice choice, String project, Map<String, String> milestoneNames,
            Map<String, @Nullable Object> data) {
    }

    /** The page of the chosen project; an empty one when no project is chosen or the chosen one keeps no tests. */
    private <T> ListView<T> listPage(@Nullable String requested, Function<ListHead, ListView<T>> page) {
        ProjectChoice choice = selectProject(choices, requested);
        boolean enabled = isTestsEnabled(choice);
        Map<String, @Nullable Object> data = new LinkedHashMap<>();
        data.put("testsNavProject", choice.selected());
        String project = enabled ? choice.selected() : null;
        if (project == null) {
            return new ListView<>(choice, false, data, new Page<>(List.of(), false, null), List.of());
        }
        Map<String, String> names = new LinkedHashMap<>();
        List<MilestoneService.Milestone> all = milestones.list(project, true).reversed();
        all.forEach(m -> names.put(m.id(), m.name()));
        data.put("milestones", all);
        return page.apply(new ListHead(choice, project, names, data));
    }

    /** The chosen project of a page of the tests: without a choice, the first that keeps tests. */
    static ProjectChoice selectProject(ChoiceLists choices, @Nullable String requested) {
        List<ProjectView> all = ChoiceLists.orderDefaultFirst(choices.projects());
        if (!VisibleText.token(requested).isEmpty()) {
            return ChoiceLists.activeOf(all, VisibleText.token(requested));
        }
        Optional<ProjectView> firstEnabled = all.stream().filter(p -> p.active() && p.testsEnabled()).findFirst();
        if (firstEnabled.isPresent()) {
            return ChoiceLists.activeOf(all, firstEnabled.orElseThrow().id());
        }
        return ChoiceLists.activeOf(all, null);
    }

    static boolean isTestsEnabled(ProjectChoice choice) {
        return choice.selectedProject() != null && choice.selectedProject().testsEnabled();
    }

    /** The text that a list is searched for, without the space around it; null when there is none. */
    static @Nullable String cleanQuery(@Nullable String raw) {
        String value = VisibleText.token(raw);
        if (value.isEmpty()) {
            return null;
        }
        if (value.length() > MAX_QUERY_LEN) {
            throw ValidationException.invalid("q", ValidationReason.MUST_BE_AT_MOST_CHARS,
                    Integer.toString(MAX_QUERY_LEN));
        }
        return value;
    }

    private static @Nullable String cleanOptional(@Nullable String raw) {
        String value = VisibleText.token(raw);
        if (value.isEmpty()) {
            return null;
        }
        return value.length() > MAX_FILTER_ID ? value.substring(0, MAX_FILTER_ID) : value;
    }

    private static @Nullable String parseKindFilter(@Nullable String raw) {
        if (VisibleText.token(raw).isEmpty()) {
            return null;
        }
        return TestCaseText.requiredKindCode(raw, "kind");
    }

    private static @Nullable TestCaseState parseCaseState(@Nullable String raw) {
        if (VisibleText.token(raw).isEmpty()) {
            return null;
        }
        return TestCaseState.parse("state", raw);
    }

    private static @Nullable TestCasePriority parsePriority(@Nullable String raw) {
        if (VisibleText.token(raw).isEmpty()) {
            return null;
        }
        return Tokens.parse("priority", raw, TestCasePriority.values());
    }

}
