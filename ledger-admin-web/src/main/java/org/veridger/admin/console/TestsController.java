// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;
import org.veridger.application.admin.TestScreens;
import org.veridger.application.admin.TestScreens.CaseListRequest;
import org.veridger.application.admin.TestScreens.NewCaseForm;
import org.veridger.application.admin.TestScreens.PlanDecisionForm;
import org.veridger.application.admin.TestScreens.PlanDecisionOutcome;
import org.veridger.application.admin.TestScreens.PlanListRequest;
import org.veridger.application.admin.TestScreens.RunDetailRequest;
import org.veridger.application.admin.TestScreens.RunListRequest;
import org.veridger.application.admin.TestScreens.WaiverDecisionForm;
import org.veridger.application.admin.TestScreens.WaiverDecisionOutcome;
import org.veridger.domain.value.OwnerIdentity;

/**
 * The test tabs of the "Tests & Verifications" area: test case catalog ({@code /tests}, {@code /tests/{id}},
 * {@code /tests/new}), milestone plans and waivers ({@code /tests/plans}, {@code /tests/revisions/{id}}), and test
 * runs ({@code /tests/runs}, {@code /tests/runs/{id}}). Each handler calls one {@link TestScreens} method and contains
 * no branching.
 */
@Controller
public class TestsController {

    /** Filter and cursor parameters for {@code GET /tests}. */
    public record CasesFilter(String project, String q, String state, String framework, Integer limit, String cursor,
            String back) {
        CaseListRequest request() {
            return new CaseListRequest(project, q, state, framework, Paging.limitOf(limit), cursor);
        }
    }

    /** Filter and dual-cursor parameters for {@code GET /tests/plans}. */
    public record PlansFilter(String project, String milestoneId, String revState, String waiverState, Integer limit,
            String revCursor, String revBack, String waiverCursor, String waiverBack) {
        PlanListRequest request() {
            return new PlanListRequest(project, milestoneId, revState, waiverState, Paging.limitOf(limit), revCursor,
                    waiverCursor);
        }

        static PlansFilter forReturn(String project, String milestoneId) {
            return new PlansFilter(project, milestoneId, null, null, null, null, null, null, null);
        }
    }

    /** Filter and cursor parameters for {@code GET /tests/runs}. */
    public record RunsFilter(String project, String milestoneId, String state, String source, Integer limit,
            String cursor, String back) {
        RunListRequest request() {
            return new RunListRequest(project, milestoneId, state, source, Paging.limitOf(limit), cursor);
        }
    }

    /** Filter and cursor parameters for {@code GET /tests/runs/{id}}. */
    public record RunResultsFilter(Boolean unmetOnly, String outcome, String q, Integer limit, String cursor,
            String back, String from) {
        RunDetailRequest request(String id) {
            return new RunDetailRequest(id, Boolean.TRUE.equals(unmetOnly), outcome, q, Paging.limitOf(limit), cursor);
        }
    }

    /** Form binding for {@code POST /tests}. */
    public record NewCaseInput(String project, String caseKey, String framework, String displayName, String sourcePath,
            String tags, String milestoneId) {
        NewCaseForm toForm() {
            return new NewCaseForm(project, caseKey, framework, displayName, sourcePath, tags, milestoneId);
        }
    }

    private final TestScreens screens;
    private final TestPages testPages;
    private final Pages pages;

    public TestsController(TestScreens screens, TestPages testPages, Pages pages) {
        this.screens = screens;
        this.testPages = testPages;
        this.pages = pages;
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
        String caseId = screens.createCase(owner, input.toForm(), pages.failure(request, "tests-case-new"));
        flash.addFlashAttribute("flashKey", "tests.cases.created");
        flash.addAttribute("id", caseId);
        return "redirect:/tests/{id}";
    }

    @GetMapping("/tests/{id}")
    String caseDetail(@PathVariable("id") String id, @RequestParam(required = false) Integer limit,
            @RequestParam(required = false) String cursor, @RequestParam(required = false) String back,
            @RequestParam(required = false) String from, Model model) {
        pages.fill(model, testPages.caseDetail(id, screens.caseDetail(id, Paging.limitOf(limit), cursor), limit,
                cursor, back, from));
        return "tests-case";
    }

    @GetMapping("/tests/plans")
    String plans(@ModelAttribute("filter") PlansFilter filter, Model model) {
        pages.fill(model, testPages.plans(filter, screens.plans(filter.request())));
        return "tests-plans";
    }

    @GetMapping("/tests/revisions/{id}")
    String revision(@PathVariable("id") String id, @RequestParam(required = false) Integer limit,
            @RequestParam(required = false) String cursor, @RequestParam(required = false) String back,
            @RequestParam(required = false) String from, Model model) {
        pages.fill(model, testPages.revision(id, screens.revision(id, Paging.limitOf(limit), cursor), limit, cursor,
                back, from));
        return "tests-revision";
    }

    @PostMapping("/tests/revisions/{id}/decision")
    String decidePlan(@PathVariable("id") String id, @RequestParam(required = false) String decision,
            @RequestParam(required = false) Long expectedVersion, @RequestParam(required = false) String reason,
            @RequestParam(required = false) String operationKey, OwnerIdentity owner, HttpServletRequest request,
            RedirectAttributes flash) {
        PlanDecisionOutcome outcome = screens.decidePlan(owner,
                new PlanDecisionForm(id, decision, expectedVersion, reason, operationKey),
                pages.failureFrom(request, "tests-revision",
                        page -> testPages.revision(id, page, null, null, null, null)));
        flash.addFlashAttribute("flashKey", testPages.planDecisionFlashKey(outcome.decision()));
        flash.addAttribute("id", outcome.revId());
        return "redirect:/tests/revisions/{id}";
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
                pages.failureFrom(request, "tests-plans",
                        view -> testPages.plans(PlansFilter.forReturn(returnProject, returnMilestoneId), view)));
        flash.addFlashAttribute("flashKey", testPages.waiverDecisionFlashKey(outcome.decision()));
        return testPages.plansRedirect(outcome);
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
