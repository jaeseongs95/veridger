// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

import java.time.Instant;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.veridger.application.admin.ChoiceLists.ProjectChoice;
import org.veridger.application.admin.TestCaseViews.CaseItemView;
import org.veridger.application.admin.TestCaseViews.CaseSpecView;
import org.veridger.application.read.CatalogService.CodeView;
import org.veridger.application.read.CaseRows;
import org.veridger.application.read.CatalogService.ProjectView;
import org.veridger.application.read.Page;
import org.veridger.application.read.TestReadService.CaseRow;
import org.veridger.application.write.ConsoleTestCaseOperation.CreateCaseCommand;
import org.veridger.application.write.ConsoleTestCaseOperation.EditCaseCommand;
import org.veridger.application.write.ConsoleTestService;
import org.veridger.database.repository.MilestoneRepository;
import org.veridger.database.repository.TestCaseRepository;
import org.veridger.database.repository.TestRunRepository;
import org.veridger.database.repository.TestTagRepository;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.LookupException;
import org.veridger.domain.rule.CodeGroup;
import org.veridger.domain.rule.TestCasePriority;
import org.veridger.domain.rule.TestCaseState;
import org.veridger.domain.rule.TestOutcome;
import org.veridger.domain.value.OwnerIdentity;
import org.veridger.domain.value.TestCaseId;
import org.veridger.domain.value.VisibleText;

/** The page of one test case and the form of a new one, with the changes that the owner makes there. */
@Service
@Transactional
@RequiredArgsConstructor
public class TestCaseScreens {

    /** The results that a refused form shows again: one page of them, as the console pages them. */
    private static final int DETAIL_LIST_LIMIT = 10;

    /** Submitted form values for {@code POST /tests}. */
    public record NewCaseForm(@Nullable String project, @Nullable String kind, @Nullable String title,
            @Nullable String summary, @Nullable String purpose, @Nullable String preconditions, @Nullable String inputs, @Nullable String steps,
            @Nullable String expectedResult, @Nullable String postconditions, @Nullable String environment,
            @Nullable String priority, List<String> tags, List<String> milestoneIds, @Nullable String operationKey) {

        public NewCaseForm(@Nullable String project, @Nullable String kind, @Nullable String title,
                @Nullable String summary, @Nullable String purpose, @Nullable String preconditions, @Nullable String inputs, @Nullable String steps,
                @Nullable String expectedResult, @Nullable String postconditions, @Nullable String environment,
                @Nullable String priority, @Nullable List<String> tags,
                @Nullable List<String> milestoneIds, @Nullable String operationKey) {
            this.project = project;
            this.kind = kind;
            this.title = title;
            this.summary = summary;
            this.purpose = purpose;
            this.preconditions = preconditions;
            this.inputs = inputs;
            this.steps = steps;
            this.expectedResult = expectedResult;
            this.postconditions = postconditions;
            this.environment = environment;
            this.priority = priority;
            this.tags = tags == null ? List.of() : List.copyOf(tags);
            this.milestoneIds = milestoneIds == null ? List.of() : List.copyOf(milestoneIds);
            this.operationKey = operationKey;
        }

        /** The same form with another operation key: the one its page shows again after a refusal. */
        NewCaseForm withOperationKey(@Nullable String key) {
            return new NewCaseForm(project, kind, title, summary, purpose, preconditions, inputs, steps, expectedResult,
                    postconditions, environment, priority, tags, milestoneIds, key);
        }
    }

    /** Submitted form values for {@code POST /tests/{id}/edit}. */
    public record EditCaseForm(@Nullable String projectId, @Nullable String id, @Nullable Long expectedVersion,
            @Nullable String title, @Nullable String summary, @Nullable String purpose, @Nullable String preconditions,
            @Nullable String inputs, @Nullable String steps, @Nullable String expectedResult,
            @Nullable String postconditions, @Nullable String environment, @Nullable String priority,
            @Nullable List<String> tags, @Nullable String state, @Nullable String reason, @Nullable String operationKey) {
    }

    /** Result of resolving {@code GET /tests/{id}}: either a page model or a 302 redirect target for a pre-v17 id. */
    public record CaseDetailResult(@Nullable PageModel page, @Nullable String redirectToId) {
    }

    /** One rename alias row on a case detail page. */
    public record CaseAliasView(String oldCaseId, String newCaseId, String recordedBy, Instant recordedAt,
            boolean incoming) {
    }

    /** One published result row on a case detail page. */
    public record CaseResultView(String runId, long runNo, String milestoneId, String milestoneName,
            String outcome, boolean flaky, int attempts, @Nullable Long durationMs, @Nullable String message,
            Instant runAt) {
    }

    private final ChoiceLists choices;
    private final MilestoneService milestones;
    private final MilestoneRepository milestoneRepo;
    private final TestCaseRepository caseRepo;
    private final TestCaseViews caseViews;
    private final CaseResultPages resultPages;
    private final ConsoleTestService consoleTests;
    private final CaseRows caseRows;

    /** Single test case detail ({@code GET /tests/{id}}); redirects 302 to the canonical v17 id if queried by pre-v17 {@code prior_id}. */
    @Transactional(readOnly = true)
    public CaseDetailResult caseDetail(@Nullable String id, int limit, @Nullable String cursor) {
        return caseDetail(id, limit, cursor, null);
    }

    /** The same, its results only those with any of {@code outcome} when some are given. */
    @Transactional(readOnly = true)
    public CaseDetailResult caseDetail(@Nullable String id, int limit, @Nullable String cursor, @Nullable List<String> outcome) {
        String raw = id == null ? null : VisibleText.token(id);
        if (TestCaseId.isPreV17Format(raw)) {
            return new CaseDetailResult(null, numberOfPriorId(raw));
        }
        String canonical = TestCaseId.of(raw).value();
        return new CaseDetailResult(caseDetailModel(canonical, limit, cursor, TestRunScreens.parseOutcomes(outcome), null), null);
    }

    /** Updates a test case from the detail page edit modal. */
    public String editCase(OwnerIdentity owner, EditCaseForm form, FailurePage<PageModel> failure) {
        String canonical = resolveMutableCaseId(form.id());
        failure.show(() -> caseDetailModel(canonical, DETAIL_LIST_LIMIT, null, List.of(), form));
        String key = FormOperationKey.required(form.operationKey());
        return consoleTests.editCase(owner, new EditCaseCommand(form.projectId(), canonical, form.expectedVersion(),
                form.title(), form.summary(), form.purpose(), form.preconditions(), form.inputs(), form.steps(), form.expectedResult(),
                form.postconditions(), form.environment(), form.priority(), form.tags(), form.state(), form.reason(),
                key)).id();
    }

    /** Links or unlinks a single case and milestone from the detail page sidebar. */
    public String changeCaseMilestone(OwnerIdentity owner, @Nullable String caseId, String milestoneId,
            boolean remove, @Nullable String operationKey, FailurePage<PageModel> failure) {
        String canonical = resolveMutableCaseId(caseId);
        failure.show(() -> caseDetailModel(canonical, DETAIL_LIST_LIMIT, null, List.of(), null));
        consoleTests.changeCaseMilestone(owner, canonical, milestoneId, remove,
                FormOperationKey.required(operationKey));
        return canonical;
    }

    /** Links a single case to a specification that it checks from the detail page, or takes one link of it away. */
    public String changeCaseSpec(OwnerIdentity owner, @Nullable String caseId, @Nullable String specId,
            @Nullable Integer linkNo, boolean remove, @Nullable String operationKey, FailurePage<PageModel> failure) {
        String canonical = resolveMutableCaseId(caseId);
        failure.show(() -> caseDetailModel(canonical, DETAIL_LIST_LIMIT, null, List.of(), null));
        consoleTests.changeCaseSpec(owner, canonical, specId, linkNo, remove, FormOperationKey.required(operationKey));
        return canonical;
    }

    /** The number of a case from its number or from the id that it had before release 17. */
    private String resolveMutableCaseId(@Nullable String rawId) {
        String raw = rawId == null ? null : VisibleText.token(rawId);
        return TestCaseId.isPreV17Format(raw) ? numberOfPriorId(raw) : TestCaseId.of(raw).value();
    }

    private String numberOfPriorId(String priorId) {
        return caseRepo.findByPriorId(priorId).map(TestCaseRepository.Case::id)
                .orElseThrow(() -> new LookupException(LookupCode.NOT_FOUND, List.of("test_case", priorId)));
    }

    private PageModel caseDetailModel(String canonical, int limit, @Nullable String cursor,
            List<TestOutcome> outcomes, @Nullable EditCaseForm failedEdit) {
        TestCaseRepository.Case found = caseRepo.findCase(canonical)
                .orElseThrow(() -> new LookupException(LookupCode.NOT_FOUND, List.of("test_case", canonical)));
        String project = found.projectId();

        List<TestCaseRepository.CaseAlias> rawAliases = caseRepo.aliasesByCase(project, canonical);
        List<CaseAliasView> aliasViews = rawAliases.stream()
                .map(a -> new CaseAliasView(a.oldCaseId(), a.newCaseId(), a.recordedBy(), a.recordedAt(),
                        Objects.equals(canonical, a.newCaseId())))
                .toList();
        // the newest milestone of the project first, as every list of milestones of the console has them
        List<MilestoneService.Milestone> allNewestFirst = milestones.list(project, true).reversed();
        List<String> newestFirst = allNewestFirst.stream().map(MilestoneService.Milestone::id).toList();
        List<TestCaseRepository.CaseMilestone> rawMilestones = caseRepo.caseMilestones(project, canonical).stream()
                .sorted(Comparator.comparingInt(m -> newestFirst.indexOf(m.milestoneId()))).toList();

        CaseResultPages.ResultPage results = resultPages.page(project, canonical, outcomes, limit, cursor);

        Set<String> milestoneIds = new LinkedHashSet<>();
        rawMilestones.forEach(m -> milestoneIds.add(m.milestoneId()));
        results.rows().forEach(e -> milestoneIds.add(e.getKey().milestoneId()));
        Map<String, String> milestoneNames = milestoneIds.isEmpty() ? Map.of() : milestoneRepo.names(milestoneIds);

        List<TestTagRepository.Tag> caseTags = caseViews.tagsOf(project, List.of(canonical))
                .getOrDefault(canonical, List.of());
        CaseItemView caseView = TestCaseViews.caseView(found, rawMilestones, milestoneNames,
                caseViews.testsOf(project, List.of(canonical)).get(canonical), caseTags);
        List<CaseSpecView> specViews = caseViews.specs(project, canonical);
        Set<String> linkedIds = new LinkedHashSet<>();
        rawMilestones.forEach(m -> linkedIds.add(m.milestoneId()));
        List<MilestoneService.Milestone> availableMilestones = allNewestFirst.stream()
                .filter(m -> m.status().acceptsWork() && !linkedIds.contains(m.id())).toList();

        // the owner of the console reads every project, so a record of any of them that the case checks is named
        Map<String, String> projectNames = choices.projectNamesById();
        Set<String> readable = Stream.concat(Stream.of(project), projectNames.keySet().stream())
                .collect(Collectors.toUnmodifiableSet());
        CaseRow checked = caseRows.checked(found, readable);
        List<CaseResultView> resultViews = results.rows().stream().map(e -> {
            TestRunRepository.Run r = e.getKey();
            TestRunRepository.Result res = e.getValue();
            return new CaseResultView(r.id(), r.runNo(), r.milestoneId(),
                    milestoneNames.getOrDefault(r.milestoneId(), r.milestoneId()), res.outcome().name(),
                    res.flaky(), res.attempts(), res.durationMs(), res.message(),
                    r.publishedAt() != null ? r.publishedAt() : r.createdAt());
        }).toList();

        // a refused form keeps the version it sent: with the current one, sending it again would undo the edit of somebody else
        EditCaseForm editForm = failedEdit != null
                ? new EditCaseForm(project, found.id(), failedEdit.expectedVersion(), failedEdit.title(), failedEdit.summary(),
                        failedEdit.purpose(), failedEdit.preconditions(), failedEdit.inputs(), failedEdit.steps(),
                        failedEdit.expectedResult(), failedEdit.postconditions(), failedEdit.environment(),
                        failedEdit.priority(), failedEdit.tags(), failedEdit.state(), failedEdit.reason(),
                        FormOperationKey.forForm(failedEdit.operationKey()))
                : new EditCaseForm(project, found.id(), found.version(), found.title(), found.summary(), found.purpose(),
                        found.preconditions(), found.inputs(), found.steps(), found.expectedResult(),
                        found.postconditions(), found.environment(),
                        found.priority() == null ? "" : found.priority().token(),
                        caseTags.stream().map(TestTagRepository.Tag::code).toList(),
                        found.state().token(), "", FormOperationKey.fresh());
        Map<String, String> unlinkKeys = new LinkedHashMap<>();
        rawMilestones.forEach(m -> unlinkKeys.put(m.milestoneId(), FormOperationKey.fresh()));
        Map<String, String> specUnlinkKeys = new LinkedHashMap<>();
        specViews.forEach(s -> specUnlinkKeys.put(s.id() + "#" + s.linkNo(), FormOperationKey.fresh()));

        Map<String, @Nullable Object> model = new LinkedHashMap<>();
        model.put("testCase", caseView);
        model.put("caseSpecs", specViews);
        model.put("specLinkOperationKey", FormOperationKey.fresh());
        model.put("specUnlinkOperationKeys", specUnlinkKeys);
        model.put("editForm", editForm);
        model.put("editFormFailed", failedEdit != null);
        model.put("tagChoices", caseViews.tagChoices(project, caseTags, editForm.tags()));
        model.put("projectName", projectNames.getOrDefault(project, project));
        model.put("availableMilestones", availableMilestones);
        model.put("milestoneLinkOperationKey", FormOperationKey.fresh());
        model.put("milestoneUnlinkOperationKeys", unlinkKeys);
        model.put("priorities", List.of(TestCasePriority.values()));
        model.put("caseStates", List.of(TestCaseState.values()));
        model.put("aliases", aliasViews);
        model.put("checkedRecords", checked.checks());
        model.put("indirectRecords", checked.indirect());
        model.put("recordTitles", caseRows.titlesOf(Stream.concat(checked.checks().stream(), checked.indirect().stream()).toList()));
        model.put("lastResult", checked.lastResult());
        model.put("resultsPage", Page.of(resultViews, results.truncated(), results.nextCursor())
                .withMatchingCount(results.matchingCount()));
        model.put("testsNavProject", project);

        return PageModel.of(model);
    }

    /** New test case form ({@code GET /tests/new}). */
    @Transactional(readOnly = true)
    public PageModel newCaseForm(@Nullable String requestedProject) {
        return newCaseFormModel(requestedProject, null);
    }

    /** Creates a test case ({@code POST /tests}); on error re-renders the form with submitted values. */
    public String createCase(OwnerIdentity owner, NewCaseForm form, FailurePage<PageModel> failure) {
        failure.show(() -> newCaseFormModel(form.project(),
                form.withOperationKey(FormOperationKey.forForm(form.operationKey()))));
        String key = FormOperationKey.required(form.operationKey());
        return consoleTests.createCase(owner, new CreateCaseCommand(form.project(), form.kind(), form.title(), form.summary(),
                form.purpose(), form.preconditions(), form.inputs(), form.steps(), form.expectedResult(),
                form.postconditions(), form.environment(), form.priority(), form.tags(), form.milestoneIds(),
                key)).id();
    }

    private PageModel newCaseFormModel(@Nullable String requestedProject, @Nullable NewCaseForm submitted) {
        ProjectChoice choice = TestScreens.selectProject(choices, requestedProject);
        boolean enabled = TestScreens.isTestsEnabled(choice);
        List<ProjectView> enabledProjects = choice.projects().stream().filter(ProjectView::testsEnabled).toList();
        List<MilestoneService.Milestone> activeMilestones = enabled && choice.selected() != null
                ? milestones.list(choice.selected(), false).reversed() : List.of();
        List<CodeView> kinds = choices.codes(CodeGroup.TEST_CASE_KIND);
        Map<String, @Nullable Object> model = new LinkedHashMap<>();
        model.put("choice", choice);
        model.put("enabledProjects", enabledProjects);
        model.put("testsEnabled", enabled);
        model.put("activeMilestones", activeMilestones);
        model.put("caseKinds", kinds);
        model.put("priorities", List.of(TestCasePriority.values()));
        model.put("caseForm", submitted != null ? submitted
                : new NewCaseForm(choice.selected(), "MANUAL", "", "", "", "", "", "", "", "", "", "", List.of(), List.of(),
                        FormOperationKey.fresh()));
        model.put("tagChoices", enabled && choice.selected() != null
                ? caseViews.tagChoices(choice.selected(), List.of(), submitted == null ? null : submitted.tags()) : List.of());
        model.put("testsNavProject", choice.selected());
        return PageModel.of(model);
    }
}
