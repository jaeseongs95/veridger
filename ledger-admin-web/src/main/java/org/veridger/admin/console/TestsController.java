// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.propertyeditors.StringTrimmerEditor;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.WebDataBinder;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.InitBinder;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;
import org.veridger.admin.web.AdminHttpExceptionAdvice;
import org.veridger.application.admin.TestScreens;
import org.veridger.application.admin.TestScreens.BulkLinkView;
import org.veridger.application.admin.TestScreens.CaseDetailResult;
import org.veridger.application.admin.TestScreens.CaseListRequest;
import org.veridger.application.admin.TestScreens.EditCaseForm;
import org.veridger.application.admin.TestScreens.NewCaseForm;
import org.veridger.application.admin.TestScreens.RunDetailRequest;
import org.veridger.application.admin.TestScreens.RunListRequest;
import org.veridger.application.admin.TestScreens.WaiverDecisionForm;
import org.veridger.application.admin.TestScreens.WaiverDecisionOutcome;
import org.veridger.application.admin.TestScreens.WaiversListRequest;
import org.veridger.domain.value.OwnerIdentity;

/**
 * The test tabs of the "Tests & Verifications" area: project-owned test cases ({@code /tests}, {@code /tests/{id}},
 * {@code /tests/new}), test runs ({@code /tests/runs}, {@code /tests/runs/{id}}), and milestone coverage &amp; waivers
 * ({@code /tests/waivers}).
 */
@Controller
public class TestsController {

    /** Filter and cursor parameters for {@code GET /tests}. */
    public record CasesFilter(@Nullable String project, @Nullable String milestoneId, @Nullable String kind, @Nullable String state, @Nullable String priority,
            @Nullable String framework, @Nullable String q, @Nullable Integer limit, @Nullable String cursor, @Nullable String back) {
        CaseListRequest request() {
            return new CaseListRequest(project, milestoneId, kind, state, priority, framework, q,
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

    /** Form binding for {@code POST /tests}. */
    public record NewCaseInput(String project, String kind, String title, String purpose, String preconditions,
            String steps, String expectedResult, String priority, String testRef, String framework, String sourcePath,
            String tags, List<String> milestoneIds, String operationKey) {
        NewCaseForm toForm() {
            return new NewCaseForm(project, kind, title, purpose, preconditions, steps, expectedResult, priority,
                    testRef, framework, sourcePath, tags, milestoneIds, operationKey);
        }
    }

    /** Form binding for {@code POST /tests/{id}/edit}. */
    public record EditCaseInput(String projectId, Long expectedVersion, String title, String purpose,
            String preconditions, String steps, String expectedResult, String priority, String testRef,
            String framework, String sourcePath, String tags, String state, String reason, String operationKey) {
        EditCaseForm toForm(String id) {
            return new EditCaseForm(projectId, id, expectedVersion, title, purpose, preconditions, steps,
                    expectedResult, priority, testRef, framework, sourcePath, tags, state, reason, operationKey);
        }
    }

    private static final java.util.Map<String, String> CASE_INPUTS = java.util.Map.ofEntries(
            java.util.Map.entry("project_id", "project"),
            java.util.Map.entry("kind", "kind"),
            java.util.Map.entry("title", "title"),
            java.util.Map.entry("purpose", "purpose"),
            java.util.Map.entry("preconditions", "preconditions"),
            java.util.Map.entry("steps", "steps"),
            java.util.Map.entry("expected_result", "expectedResult"),
            java.util.Map.entry("priority", "priority"),
            java.util.Map.entry("test_ref", "testRef"),
            java.util.Map.entry("framework", "framework"),
            java.util.Map.entry("source_path", "sourcePath"),
            java.util.Map.entry("tags", "tags"),
            java.util.Map.entry("state", "state"),
            java.util.Map.entry("reason", "reason"),
            java.util.Map.entry("milestone_ids", "milestoneIds"),
            java.util.Map.entry(AdminHttpExceptionAdvice.TAKEN_VALUE, "testRef"));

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
    String cases(@ModelAttribute("filter") CasesFilter filter, Model model) {
        pages.fill(model, testPages.cases(filter, screens.cases(filter.request())));
        return "tests-cases";
    }

    @GetMapping("/tests/new")
    String newCaseForm(@RequestParam(required = false) String project, Model model) {
        pages.fill(model, screens.newCaseForm(project));
        return "tests-case-new";
    }

    @PostMapping("/tests")
    String createCase(@ModelAttribute("caseForm") NewCaseInput input, OwnerIdentity owner, HttpServletRequest request,
            RedirectAttributes flash) {
        String caseId = screens.createCase(owner, input.toForm(), pages.failure(request, "tests-case-new", CASE_INPUTS));
        flash.addFlashAttribute("flashKey", "tests.cases.created");
        flash.addAttribute("id", caseId);
        return "redirect:/tests/{id}";
    }

    @GetMapping("/tests/{id:[A-Za-z0-9_]+-TC-[A-Za-z0-9_-]+}")
    String caseDetail(@PathVariable("id") String id, @RequestParam(required = false) Integer limit,
            @RequestParam(required = false) String cursor, @RequestParam(required = false) String back,
            @RequestParam(required = false) String from, Model model, RedirectAttributes redirect) {
        CaseDetailResult resolved = screens.caseDetail(id, Paging.limitOf(limit), cursor);
        return testPages.caseDetailView(id, resolved, limit, cursor, back, from, model, redirect, pages);
    }

    @PostMapping("/tests/{id:[A-Za-z0-9_]+-TC-[A-Za-z0-9_-]+}/edit")
    String editCase(@PathVariable("id") String id, @ModelAttribute("editForm") EditCaseInput input,
            OwnerIdentity owner, HttpServletRequest request, RedirectAttributes flash) {
        String caseId = screens.editCase(owner, input.toForm(id),
                pages.failureFrom(request, "tests-case", CASE_INPUTS,
                        page -> testPages.caseDetail(id, page, null, null, null, null)));
        flash.addFlashAttribute("flashKey", "tests.cases.updated");
        flash.addAttribute("id", caseId);
        return "redirect:/tests/{id}";
    }

    @PostMapping("/tests/{id:[A-Za-z0-9_]+-TC-[A-Za-z0-9_-]+}/milestones")
    String changeCaseMilestone(@PathVariable("id") String id, @RequestParam String milestoneId,
            @RequestParam(defaultValue = "false") boolean remove, @RequestParam(required = false) String operationKey,
            OwnerIdentity owner, HttpServletRequest request, RedirectAttributes flash) {
        String caseId = screens.changeCaseMilestone(owner, id, milestoneId, remove, operationKey,
                pages.failureFrom(request, "tests-case",
                        page -> testPages.caseDetail(id, page, null, null, null, null)));
        flash.addFlashAttribute("flashKey", testPages.caseMilestoneFlashKey(remove));
        flash.addAttribute("id", caseId);
        return "redirect:/tests/{id}";
    }

    @GetMapping("/tests/waivers")
    String waivers(@ModelAttribute("filter") WaiversFilter filter, Model model) {
        pages.fill(model, testPages.waivers(filter, screens.waivers(filter.request())));
        return "tests-waivers";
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
    String runs(@ModelAttribute("filter") RunsFilter filter, Model model) {
        pages.fill(model, testPages.runs(filter, screens.runs(filter.request())));
        return "tests-runs";
    }

    @GetMapping("/tests/runs/{id}")
    String runDetail(@PathVariable("id") String id, @ModelAttribute("filter") RunResultsFilter filter, Model model) {
        pages.fill(model, testPages.runDetail(id, filter, screens.runDetail(filter.request(id))));
        return "tests-run";
    }
}
