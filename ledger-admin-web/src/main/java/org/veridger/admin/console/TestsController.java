// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.propertyeditors.StringTrimmerEditor;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.WebDataBinder;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.InitBinder;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.ModelAndView;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;
import org.veridger.application.admin.TestScreens;
import org.veridger.application.admin.TestRunScreens;
import org.veridger.application.admin.TestCaseScreens;
import org.veridger.application.admin.TestCaseScreens.CaseDetailResult;
import org.veridger.application.admin.TestScreens.CaseListRequest;
import org.veridger.application.admin.TestCaseScreens.EditCaseForm;
import org.veridger.application.admin.TestCaseScreens.NewCaseForm;
import org.veridger.application.admin.TestScreens.NewTagForm;
import org.veridger.application.admin.TestScreens.RenameTagForm;
import org.veridger.application.admin.TestRunScreens.RunDetailRequest;
import org.veridger.application.admin.TestScreens.TagStateForm;
import org.veridger.domain.rule.TestTagState;
import org.veridger.domain.value.FilterValues;
import org.veridger.domain.value.OwnerIdentity;

/**
 * The tabs of the "Tests" area: project-owned test cases ({@code /tests}, {@code /tests/{id}},
 * {@code /tests/new}), their tags (a dialog of the list), and one test run ({@code /tests/runs/{id}}).
 */
@Controller
@RequiredArgsConstructor
public class TestsController {

    /** Filter and cursor parameters for {@code GET /tests}; {@code manageTags} opens the dialog of the tags. */
    public record CasesFilter(@Nullable String project, @Nullable String milestoneId, @Nullable List<String> kind, @Nullable List<String> state, @Nullable List<String> priority,
            @Nullable List<String> tag, @Nullable Boolean withoutTest, @Nullable String q, @Nullable Integer limit, @Nullable String cursor,
            @Nullable String back, @Nullable Boolean manageTags, @Nullable Boolean unlinked) {

        private static final Set<String> PARAMETERS = Set.of("project", "milestoneId", "kind", "state", "priority", "tag",
                "withoutTest", "unlinked", "q", "limit", "cursor", "back");

        /**
         * The list of {@code project} that a form of the tags goes back to, with their dialog open: the address the form
         * carried when it is a page of that list ({@link ReturnTo#parse}), else its first page.
         */
        static CasesFilter returnedTo(@Nullable String returnTo, @Nullable String project) {
            return ReturnTo.parse(returnTo, TestPages.CASES_PATH, PARAMETERS)
                    .filter(page -> Objects.equals(page.first("project"), project))
                    .map(page -> new CasesFilter(project, page.first("milestoneId"), page.all("kind"), page.all("state"),
                            page.all("priority"), page.all("tag"), "true".equals(page.first("withoutTest")), page.first("q"),
                            page.limit(), page.first("cursor"), page.first("back"), true, "true".equals(page.first("unlinked"))))
                    .orElse(new CasesFilter(project, null, null, null, null, null, null, null, null, null, null, true, null));
        }

        CaseListRequest request() {
            return new CaseListRequest(project, milestoneId, kind, state, priority, tag, Boolean.TRUE.equals(withoutTest), q,
                    Paging.limitOf(limit), cursor, Boolean.TRUE.equals(unlinked));
        }
    }

    /** Filter and cursor parameters for {@code GET /tests/runs/{id}}. */
    public record RunResultsFilter(@Nullable Boolean unmetOnly, @Nullable List<String> outcome, @Nullable String q, @Nullable Integer limit, @Nullable String cursor,
            @Nullable String back, @Nullable String from) {
        RunDetailRequest request(String id) {
            return new RunDetailRequest(id, Boolean.TRUE.equals(unmetOnly), outcome, q, TestPages.resultLimit(limit), cursor);
        }
    }

    /** Form binding for the forms of the tags: {@code state} is only in the forms that retire a tag or bring it back. */
    public record TagInput(@Nullable String project, @Nullable String code, @Nullable String name, @Nullable String state,
            @Nullable Long expectedVersion, @Nullable String operationKey, @Nullable String returnTo) {
        CasesFilter shown() {
            return CasesFilter.returnedTo(returnTo, project);
        }
    }

    /** Form binding for {@code POST /tests}. */
    public record NewCaseInput(@Nullable String project, @Nullable String kind, @Nullable String title,
            @Nullable String summary, @Nullable String purpose, @Nullable String preconditions, @Nullable String inputs, @Nullable String steps,
            @Nullable String expectedResult, @Nullable String postconditions, @Nullable String environment,
            @Nullable String priority, @Nullable List<String> tags, @Nullable List<String> milestoneIds,
            @Nullable String operationKey) {
        NewCaseForm toForm() {
            return new NewCaseForm(project, kind, title, summary, purpose, preconditions, inputs, steps, expectedResult,
                    postconditions, environment, priority, tags, milestoneIds, operationKey);
        }
    }

    /** Form binding for {@code POST /tests/{id}/edit}. */
    public record EditCaseInput(@Nullable String projectId, @Nullable Long expectedVersion, @Nullable String title,
            @Nullable String summary, @Nullable String purpose, @Nullable String preconditions, @Nullable String inputs, @Nullable String steps,
            @Nullable String expectedResult, @Nullable String postconditions, @Nullable String environment,
            @Nullable String priority, @Nullable List<String> tags, @Nullable String state, @Nullable String reason,
            @Nullable String operationKey) {
        EditCaseForm toForm(String id) {
            return new EditCaseForm(projectId, id, expectedVersion, title, summary, purpose, preconditions, inputs, steps,
                    expectedResult, postconditions, environment, priority, tags, state, reason, operationKey);
        }
    }

    static final Map<String, String> CASE_INPUTS = Map.ofEntries(
            Map.entry("project_id", "project"),
            Map.entry("kind", "kind"),
            Map.entry("title", "title"),
            Map.entry("summary", "summary"),
            Map.entry("purpose", "purpose"),
            Map.entry("preconditions", "preconditions"),
            Map.entry("inputs", "inputs"),
            Map.entry("steps", "steps"),
            Map.entry("expected_result", "expectedResult"),
            Map.entry("postconditions", "postconditions"),
            Map.entry("environment", "environment"),
            Map.entry("priority", "priority"),
            Map.entry("tags", "tags"),
            Map.entry("state", "state"),
            Map.entry("reason", "reason"),
            Map.entry("milestone_ids", "milestoneIds"));

    static final Map<String, String> TAG_INPUTS = Map.of("code", "code", "name", "name");

    /**
     * The link of a case to a specification names the specification by the path {@code id} of the link (TestLinkOperation) when it
     * is empty, and by {@code spec_id} when it is no number of a specification (SpecId).
     */
    static final Map<String, String> SPEC_INPUTS = Map.of("id", "specId", "spec_id", "specId");

    private final TestScreens screens;
    private final TestCaseScreens caseScreens;
    private final TestRunScreens runScreens;
    private final TestPages testPages;
    private final Pages pages;

    /**
     * The service takes null as "keep the value", so a title or a purpose that the owner emptied must not become null here as it
     * does in the other forms: it would be kept and the edit reported as saved.
     */
    @InitBinder("editForm")
    void keepEmptyTexts(WebDataBinder binder) {
        binder.registerCustomEditor(String.class, new StringTrimmerEditor(false));
    }

    @GetMapping("/tests")
    ModelAndView cases(@ModelAttribute("filter") CasesFilter filter) {
        return pages.page("tests-cases", testPages.cases(filter, screens.cases(filter.request())));
    }

    @GetMapping("/tests/new")
    ModelAndView newCaseForm(@RequestParam(required = false) String project) {
        return pages.page("tests-case-new", caseScreens.newCaseForm(project));
    }

    @PostMapping("/tests")
    String createCase(@ModelAttribute("caseForm") NewCaseInput input, OwnerIdentity owner, HttpServletRequest request,
            RedirectAttributes flash) {
        String caseId = caseScreens.createCase(owner, input.toForm(), pages.failure(request, "tests-case-new", CASE_INPUTS));
        flash.addAttribute("id", caseId);
        return FlashKeys.redirect(flash, "tests.cases.created", "/tests/{id}");
    }

    @GetMapping("/tests/{id:[A-Za-z0-9_]+-TC-[A-Za-z0-9_-]+}")
    ModelAndView caseDetail(@PathVariable("id") String id, @RequestParam(required = false) Integer limit,
            @RequestParam(required = false) String cursor, @RequestParam(required = false) String back,
            @RequestParam(required = false) String from, @RequestParam(required = false) List<String> outcome) {
        List<String> outcomes = FilterValues.given(outcome);
        CaseDetailResult resolved = caseScreens.caseDetail(id, TestPages.resultLimit(limit), cursor, outcomes);
        return testPages.caseDetailView(id, resolved, outcomes, limit, cursor, back, from, pages);
    }

    @PostMapping("/tests/{id:[A-Za-z0-9_]+-TC-[A-Za-z0-9_-]+}/edit")
    String editCase(@PathVariable("id") String id, @ModelAttribute("editForm") EditCaseInput input,
            OwnerIdentity owner, HttpServletRequest request, RedirectAttributes flash) {
        String caseId = caseScreens.editCase(owner, input.toForm(id),
                pages.failureFrom(request, "tests-case", CASE_INPUTS,
                        page -> testPages.caseDetail(id, page)));
        flash.addAttribute("id", caseId);
        return FlashKeys.redirect(flash, "tests.cases.updated", "/tests/{id}");
    }

    @PostMapping("/tests/{id:[A-Za-z0-9_]+-TC-[A-Za-z0-9_-]+}/milestones")
    String changeCaseMilestone(@PathVariable("id") String id, @RequestParam String milestoneId,
            @RequestParam(defaultValue = "false") boolean remove, @RequestParam(required = false) String operationKey,
            OwnerIdentity owner, HttpServletRequest request, RedirectAttributes flash) {
        String caseId = caseScreens.changeCaseMilestone(owner, id, milestoneId, remove, operationKey,
                pages.failureFrom(request, "tests-case", page -> testPages.refusedCaseMilestone(id, page)));
        flash.addAttribute("id", caseId);
        return FlashKeys.redirect(flash, testPages.caseMilestoneFlashKey(remove), "/tests/{id}");
    }

    @PostMapping("/tests/{id:[A-Za-z0-9_]+-TC-[A-Za-z0-9_-]+}/specs")
    String changeCaseSpec(@PathVariable("id") String id, @RequestParam(required = false) String specId,
            @RequestParam(required = false) Integer linkNo, @RequestParam(defaultValue = "false") boolean remove,
            @RequestParam(required = false) String operationKey, OwnerIdentity owner, HttpServletRequest request,
            RedirectAttributes flash) {
        String caseId = caseScreens.changeCaseSpec(owner, id, specId, linkNo, remove, operationKey,
                pages.failureFrom(request, "tests-case", SPEC_INPUTS,
                        page -> testPages.refusedCaseSpec(id, page, specId, remove)));
        flash.addAttribute("id", caseId);
        return FlashKeys.redirect(flash, testPages.caseSpecFlashKey(remove), "/tests/{id}");
    }

    @PostMapping("/tests/tags")
    String createTag(@ModelAttribute TagInput input, OwnerIdentity owner, HttpServletRequest request,
            RedirectAttributes flash) {
        CasesFilter shown = input.shown();
        String code = screens.createTag(owner,
                new NewTagForm(input.project(), input.code(), input.name(), input.operationKey()), shown.request(),
                pages.failureFrom(request, "tests-cases", TAG_INPUTS, view -> testPages.refusedTags(shown, view)));
        return FlashKeys.redirect(flash, new FlashKeys.FlashMessage("tests.tags.created", List.of(code)),
                testPages.casesHref(shown));
    }

    @PostMapping("/tests/tags/rename")
    String renameTag(@ModelAttribute TagInput input, OwnerIdentity owner, HttpServletRequest request,
            RedirectAttributes flash) {
        CasesFilter shown = input.shown();
        String code = screens.renameTag(owner,
                new RenameTagForm(input.project(), input.code(), input.name(), input.expectedVersion(), input.operationKey()),
                shown.request(),
                pages.failureFrom(request, "tests-cases", TAG_INPUTS, view -> testPages.refusedTags(shown, view)));
        return FlashKeys.redirect(flash, new FlashKeys.FlashMessage("tests.tags.renamed", List.of(code)),
                testPages.casesHref(shown));
    }

    @PostMapping("/tests/tags/state")
    String changeTagState(@ModelAttribute TagInput input, OwnerIdentity owner, HttpServletRequest request,
            RedirectAttributes flash) {
        CasesFilter shown = input.shown();
        TestTagState state = screens.changeTagState(owner,
                new TagStateForm(input.project(), input.code(), input.state(), input.expectedVersion(), input.operationKey()),
                shown.request(), pages.failureFrom(request, "tests-cases", view -> testPages.refusedTags(shown, view)));
        return FlashKeys.redirect(flash,
                new FlashKeys.FlashMessage(testPages.tagStateFlashKey(state), List.of(String.valueOf(input.code()))),
                testPages.casesHref(shown));
    }

    @GetMapping("/tests/runs/{id}")
    ModelAndView runDetail(@PathVariable("id") String id, @ModelAttribute("filter") RunResultsFilter filter) {
        return pages.page("tests-run", testPages.runDetail(id, filter, runScreens.runDetail(filter.request(id))));
    }
}
