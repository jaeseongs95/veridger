// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import java.util.Objects;
import java.util.Set;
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
import org.veridger.application.admin.TestScreens.BulkLinkView;
import org.veridger.application.admin.TestScreens.CaseDetailResult;
import org.veridger.application.admin.TestScreens.CaseListRequest;
import org.veridger.application.admin.TestScreens.EditCaseForm;
import org.veridger.application.admin.TestScreens.NewCaseForm;
import org.veridger.application.admin.TestScreens.NewTagForm;
import org.veridger.application.admin.TestScreens.RenameTagForm;
import org.veridger.application.admin.TestScreens.RunDetailRequest;
import org.veridger.application.admin.TestScreens.RunListRequest;
import org.veridger.application.admin.TestScreens.TagListRequest;
import org.veridger.application.admin.TestScreens.TagStateForm;
import org.veridger.application.admin.TestScreens.WaiverDecisionForm;
import org.veridger.application.admin.TestScreens.WaiverDecisionOutcome;
import org.veridger.application.admin.TestScreens.WaiversListRequest;
import org.veridger.domain.rule.TestTagState;
import org.veridger.domain.value.OwnerIdentity;

/**
 * The test tabs of the "Tests & Verifications" area: project-owned test cases ({@code /tests}, {@code /tests/{id}},
 * {@code /tests/new}) and their tags ({@code /tests/tags}), test runs ({@code /tests/runs}, {@code /tests/runs/{id}}),
 * and milestone coverage &amp; waivers ({@code /tests/waivers}).
 */
@Controller
public class TestsController {

    /** Filter and cursor parameters for {@code GET /tests}. */
    public record CasesFilter(@Nullable String project, @Nullable String milestoneId, @Nullable String kind, @Nullable String state, @Nullable String priority,
            @Nullable Boolean withoutTest, @Nullable String q, @Nullable Integer limit, @Nullable String cursor, @Nullable String back) {
        CaseListRequest request() {
            return new CaseListRequest(project, milestoneId, kind, state, priority, Boolean.TRUE.equals(withoutTest), q,
                    Paging.limitOf(limit), cursor);
        }
    }

    /** Filter and cursor parameters for {@code GET /tests/waivers}. */
    public record WaiversFilter(@Nullable String project, @Nullable String milestoneId, @Nullable String waiverState, @Nullable Integer limit,
            @Nullable String waiverCursor, @Nullable String waiverBack) {
        WaiversListRequest request() {
            return new WaiversListRequest(project, milestoneId, waiverState, Paging.limitOf(limit), waiverCursor);
        }

        static WaiversFilter forReturn(@Nullable String project, @Nullable String milestoneId) {
            return new WaiversFilter(project, milestoneId, null, null, null, null);
        }
    }

    /** Filter and cursor parameters for {@code GET /tests/runs}. */
    public record RunsFilter(@Nullable String project, @Nullable String milestoneId, @Nullable String state, @Nullable String source, @Nullable Integer limit,
            @Nullable String cursor, @Nullable String back) {
        RunListRequest request() {
            return new RunListRequest(project, milestoneId, state, source, Paging.limitOf(limit), cursor);
        }
    }

    /** Filter and cursor parameters for {@code GET /tests/runs/{id}}. */
    public record RunResultsFilter(@Nullable Boolean unmetOnly, @Nullable String outcome, @Nullable String q, @Nullable Integer limit, @Nullable String cursor,
            @Nullable String back, @Nullable String from) {
        RunDetailRequest request(String id) {
            return new RunDetailRequest(id, Boolean.TRUE.equals(unmetOnly), outcome, q, Paging.limitOf(limit), cursor);
        }
    }

    /** Cursor parameters for {@code GET /tests/tags}. */
    public record TagsFilter(@Nullable String project, @Nullable Integer limit, @Nullable String cursor, @Nullable String back) {

        private static final Set<String> PARAMETERS = Set.of("project", "limit", "cursor", "back");

        /**
         * The page of the tags of {@code project} that a form goes back to: the address the form carried when it is a page of
         * them ({@link ReturnTo#parse}), else their first page.
         */
        static TagsFilter returnedTo(@Nullable String returnTo, @Nullable String project) {
            return ReturnTo.parse(returnTo, TestPages.TAGS_PATH, PARAMETERS)
                    .filter(page -> Objects.equals(page.first("project"), project))
                    .map(page -> new TagsFilter(project, page.limit(), page.first("cursor"), page.first("back")))
                    .orElse(new TagsFilter(project, null, null, null));
        }

        TagListRequest request() {
            return new TagListRequest(project, Paging.limitOf(limit), cursor);
        }
    }

    /** Form binding for the forms of {@code /tests/tags}: {@code state} is only in the forms that retire a tag or bring it back. */
    public record TagInput(@Nullable String project, @Nullable String code, @Nullable String name, @Nullable String state,
            @Nullable Long expectedVersion, @Nullable String operationKey, @Nullable String returnTo) {
        TagsFilter shown() {
            return TagsFilter.returnedTo(returnTo, project);
        }
    }

    /** Form binding for {@code POST /tests}. */
    public record NewCaseInput(String project, String kind, String title, String purpose, String preconditions,
            String inputs, String steps, String expectedResult, String postconditions, String environment,
            String priority, List<String> tags, List<String> milestoneIds, String operationKey) {
        NewCaseForm toForm() {
            return new NewCaseForm(project, kind, title, purpose, preconditions, inputs, steps, expectedResult,
                    postconditions, environment, priority, tags, milestoneIds, operationKey);
        }
    }

    /** Form binding for {@code POST /tests/{id}/edit}. */
    public record EditCaseInput(String projectId, Long expectedVersion, String title, String purpose,
            String preconditions, String inputs, String steps, String expectedResult, String postconditions,
            String environment, String priority, List<String> tags, String state, String reason, String operationKey) {
        EditCaseForm toForm(String id) {
            return new EditCaseForm(projectId, id, expectedVersion, title, purpose, preconditions, inputs, steps,
                    expectedResult, postconditions, environment, priority, tags, state, reason, operationKey);
        }
    }

    private static final java.util.Map<String, String> CASE_INPUTS = java.util.Map.ofEntries(
            java.util.Map.entry("project_id", "project"),
            java.util.Map.entry("kind", "kind"),
            java.util.Map.entry("title", "title"),
            java.util.Map.entry("purpose", "purpose"),
            java.util.Map.entry("preconditions", "preconditions"),
            java.util.Map.entry("inputs", "inputs"),
            java.util.Map.entry("steps", "steps"),
            java.util.Map.entry("expected_result", "expectedResult"),
            java.util.Map.entry("postconditions", "postconditions"),
            java.util.Map.entry("environment", "environment"),
            java.util.Map.entry("priority", "priority"),
            java.util.Map.entry("tags", "tags"),
            java.util.Map.entry("state", "state"),
            java.util.Map.entry("reason", "reason"),
            java.util.Map.entry("milestone_ids", "milestoneIds"));

    private static final java.util.Map<String, String> TAG_INPUTS = java.util.Map.of("code", "code", "name", "name");

    private static final java.util.Map<String, String> SPEC_INPUTS = java.util.Map.of("spec_id", "specId");

    private final TestScreens screens;
    private final TestPages testPages;
    private final Pages pages;

    public TestsController(TestScreens screens, TestPages testPages, Pages pages) {
        this.screens = screens;
        this.testPages = testPages;
        this.pages = pages;
    }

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
        return pages.page("tests-case-new", screens.newCaseForm(project));
    }

    @PostMapping("/tests")
    String createCase(@ModelAttribute("caseForm") NewCaseInput input, OwnerIdentity owner, HttpServletRequest request,
            RedirectAttributes flash) {
        String caseId = screens.createCase(owner, input.toForm(), pages.failure(request, "tests-case-new", CASE_INPUTS));
        flash.addAttribute("id", caseId);
        return FlashKeys.redirect(flash, "tests.cases.created", "/tests/{id}");
    }

    @GetMapping("/tests/{id:[A-Za-z0-9_]+-TC-[A-Za-z0-9_-]+}")
    ModelAndView caseDetail(@PathVariable("id") String id, @RequestParam(required = false) Integer limit,
            @RequestParam(required = false) String cursor, @RequestParam(required = false) String back,
            @RequestParam(required = false) String from) {
        CaseDetailResult resolved = screens.caseDetail(id, Paging.limitOf(limit), cursor);
        return testPages.caseDetailView(id, resolved, limit, cursor, back, from, pages);
    }

    @PostMapping("/tests/{id:[A-Za-z0-9_]+-TC-[A-Za-z0-9_-]+}/edit")
    String editCase(@PathVariable("id") String id, @ModelAttribute("editForm") EditCaseInput input,
            OwnerIdentity owner, HttpServletRequest request, RedirectAttributes flash) {
        String caseId = screens.editCase(owner, input.toForm(id),
                pages.failureFrom(request, "tests-case", CASE_INPUTS,
                        page -> testPages.caseDetail(id, page, null, null, null, null)));
        flash.addAttribute("id", caseId);
        return FlashKeys.redirect(flash, "tests.cases.updated", "/tests/{id}");
    }

    @PostMapping("/tests/{id:[A-Za-z0-9_]+-TC-[A-Za-z0-9_-]+}/milestones")
    String changeCaseMilestone(@PathVariable("id") String id, @RequestParam String milestoneId,
            @RequestParam(defaultValue = "false") boolean remove, @RequestParam(required = false) String operationKey,
            OwnerIdentity owner, HttpServletRequest request, RedirectAttributes flash) {
        String caseId = screens.changeCaseMilestone(owner, id, milestoneId, remove, operationKey,
                pages.failureFrom(request, "tests-case",
                        page -> testPages.caseDetail(id, page, null, null, null, null)));
        flash.addAttribute("id", caseId);
        return FlashKeys.redirect(flash, testPages.caseMilestoneFlashKey(remove), "/tests/{id}");
    }

    @PostMapping("/tests/{id:[A-Za-z0-9_]+-TC-[A-Za-z0-9_-]+}/specs")
    String changeCaseSpec(@PathVariable("id") String id, @RequestParam(required = false) String specId,
            @RequestParam(defaultValue = "false") boolean remove, @RequestParam(required = false) String operationKey,
            OwnerIdentity owner, HttpServletRequest request, RedirectAttributes flash) {
        String caseId = screens.changeCaseSpec(owner, id, specId, remove, operationKey,
                pages.failureFrom(request, "tests-case", SPEC_INPUTS,
                        page -> testPages.refusedCaseSpec(id, page, specId, remove)));
        flash.addAttribute("id", caseId);
        return FlashKeys.redirect(flash, testPages.caseSpecFlashKey(remove), "/tests/{id}");
    }

    @GetMapping("/tests/tags")
    ModelAndView tags(@ModelAttribute("filter") TagsFilter filter) {
        return pages.page("tests-tags", testPages.tags(filter, screens.tags(filter.request())));
    }

    @PostMapping("/tests/tags")
    String createTag(@ModelAttribute TagInput input, OwnerIdentity owner, HttpServletRequest request,
            RedirectAttributes flash) {
        TagsFilter shown = input.shown();
        String code = screens.createTag(owner,
                new NewTagForm(input.project(), input.code(), input.name(), input.operationKey()), shown.request(),
                pages.failureFrom(request, "tests-tags", TAG_INPUTS, view -> testPages.tags(shown, view)));
        return FlashKeys.redirect(flash, new FlashKeys.FlashMessage("tests.tags.created", List.of(code)),
                testPages.tagsHref(new TagsFilter(input.project(), shown.limit(), null, null)));
    }

    @PostMapping("/tests/tags/rename")
    String renameTag(@ModelAttribute TagInput input, OwnerIdentity owner, HttpServletRequest request,
            RedirectAttributes flash) {
        TagsFilter shown = input.shown();
        String code = screens.renameTag(owner,
                new RenameTagForm(input.project(), input.code(), input.name(), input.expectedVersion(), input.operationKey()),
                shown.request(),
                pages.failureFrom(request, "tests-tags", TAG_INPUTS, view -> testPages.tags(shown, view)));
        return FlashKeys.redirect(flash, new FlashKeys.FlashMessage("tests.tags.renamed", List.of(code)),
                testPages.tagsHref(shown));
    }

    @PostMapping("/tests/tags/state")
    String changeTagState(@ModelAttribute TagInput input, OwnerIdentity owner, HttpServletRequest request,
            RedirectAttributes flash) {
        TagsFilter shown = input.shown();
        TestTagState state = screens.changeTagState(owner,
                new TagStateForm(input.project(), input.code(), input.state(), input.expectedVersion(), input.operationKey()),
                shown.request(), pages.failureFrom(request, "tests-tags", view -> testPages.tags(shown, view)));
        return FlashKeys.redirect(flash,
                new FlashKeys.FlashMessage(testPages.tagStateFlashKey(state), List.of(String.valueOf(input.code()))),
                testPages.tagsHref(shown));
    }

    @GetMapping("/tests/waivers")
    ModelAndView waivers(@ModelAttribute("filter") WaiversFilter filter) {
        return pages.page("tests-waivers", testPages.waivers(filter, screens.waivers(filter.request())));
    }

    @PostMapping("/tests/waivers/{id}/decision")
    String decideWaiver(@PathVariable("id") String id, @RequestParam(required = false) String decision,
            @RequestParam(required = false) Long expectedVersion, @RequestParam(required = false) String reason,
            @RequestParam(required = false) String operationKey, @RequestParam(required = false) String returnProject,
            @RequestParam(required = false) String returnMilestoneId, OwnerIdentity owner, HttpServletRequest request,
            RedirectAttributes flash) {
        WaiverDecisionOutcome outcome = screens.decideWaiver(owner,
                new WaiverDecisionForm(id, decision, expectedVersion, reason, operationKey, returnProject,
                        returnMilestoneId),
                Paging.limitOf(null),
                pages.failureFrom(request, "tests-waivers", Pages.REASON_INPUTS,
                        view -> testPages.waivers(WaiversFilter.forReturn(returnProject, returnMilestoneId), view)));
        flash.addFlashAttribute("flashKey", testPages.waiverDecisionFlashKey(outcome.decision()));
        return testPages.waiversRedirect(outcome.projectId(), outcome.milestoneId(), true);
    }

    @PostMapping("/tests/waivers/bulk-link")
    String bulkLinkActiveCases(@RequestParam String project, @RequestParam String milestoneId,
            @RequestParam(required = false) String operationKey, OwnerIdentity owner,
            HttpServletRequest request, RedirectAttributes flash) {
        BulkLinkView result = screens.bulkLinkActiveCases(owner, project, milestoneId, operationKey,
                Paging.limitOf(null),
                pages.failureFrom(request, "tests-waivers",
                        view -> testPages.waivers(WaiversFilter.forReturn(project, milestoneId), view)));
        flash.addFlashAttribute("flashKey", "tests.waivers.bulkLinked");
        flash.addFlashAttribute("flashArgs", new Object[] {result.linkedCount(), result.skippedCount()});
        return testPages.waiversRedirect(result.projectId(), result.milestoneId(), false);
    }

    @PostMapping("/tests/waivers/carry-over")
    String carryOverCases(@RequestParam String project, @RequestParam String fromMilestoneId,
            @RequestParam String toMilestoneId, @RequestParam(required = false) String operationKey,
            OwnerIdentity owner, HttpServletRequest request, RedirectAttributes flash) {
        BulkLinkView result = screens.carryOverCases(owner, project, fromMilestoneId, toMilestoneId,
                operationKey, Paging.limitOf(null),
                pages.failureFrom(request, "tests-waivers",
                        view -> testPages.waivers(WaiversFilter.forReturn(project, toMilestoneId), view)));
        flash.addFlashAttribute("flashKey", "tests.waivers.carriedOver");
        flash.addFlashAttribute("flashArgs", new Object[] {result.linkedCount(), result.skippedCount()});
        return testPages.waiversRedirect(result.projectId(), result.milestoneId(), false);
    }

    @GetMapping("/tests/runs")
    ModelAndView runs(@ModelAttribute("filter") RunsFilter filter) {
        return pages.page("tests-runs", testPages.runs(filter, screens.runs(filter.request())));
    }

    @GetMapping("/tests/runs/{id}")
    ModelAndView runDetail(@PathVariable("id") String id, @ModelAttribute("filter") RunResultsFilter filter) {
        return pages.page("tests-run", testPages.runDetail(id, filter, screens.runDetail(filter.request(id))));
    }
}
