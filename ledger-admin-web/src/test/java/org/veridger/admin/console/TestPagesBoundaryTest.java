// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.servlet.mvc.support.RedirectAttributesModelMap;
import org.veridger.admin.console.TestsController.PlansFilter;
import org.veridger.admin.console.TestsController.RunResultsFilter;
import org.veridger.application.admin.ChoiceLists.ProjectChoice;
import org.veridger.application.admin.FailurePage;
import org.veridger.application.admin.PageModel;
import org.veridger.application.admin.TestScreens;
import org.veridger.application.admin.TestScreens.PlansView;
import org.veridger.application.admin.TestScreens.WaiverDecisionOutcome;
import org.veridger.application.read.Page;
import org.veridger.domain.value.OwnerIdentity;

class TestPagesBoundaryTest {

    @Test
    void testPagesBadgeClassDetailFallbacksFlashKeysRedirectsAndControllerWaiverFailureCallback() {
        TestPages testPages = new TestPages(new Links());

        // badgeClass: blank/null and unknown tokens fall back to neutral, known tokens map to modifier classes.
        assertThat(testPages.badgeClass(null)).isEqualTo("badge badge-neutral");
        assertThat(testPages.badgeClass("   ")).isEqualTo("badge badge-neutral");
        assertThat(testPages.badgeClass("UNKNOWN_STATE")).isEqualTo("badge badge-neutral");
        assertThat(testPages.badgeClass("PASS")).isEqualTo("badge badge-PASS");

        // caseDetail: valid /tests?from vs invalid/missing from, non-String project, non-Page resultsPage.
        PageModel validCasePage = PageModel.of(Map.of("testsNavProject", "P1", "resultsPage",
                new Page<>(List.of(), false, "cur-1")));
        PageModel cdFromList = testPages.caseDetail("ACME-TC-000001", validCasePage, 25, null, null, "/tests?project=P1");
        assertThat(cdFromList.attributes().get("backHref")).isEqualTo("/tests?project=P1");

        PageModel rawCasePage = PageModel.of(Map.of("testsNavProject", 123, "resultsPage", "not-a-page"));
        PageModel cdFallback = testPages.caseDetail("ACME-TC-000001", rawCasePage, null, null, null, "https://evil.example");
        assertThat(cdFallback.attributes().get("backHref")).isEqualTo("/tests");

        // revision: valid /tests/plans from vs fallback, non-String projectId, non-Page diffsPage.
        PageModel validRevPage = PageModel.of(Map.of("projectId", "P1", "diffsPage",
                new Page<>(List.of(), false, "cur-2")));
        PageModel revFromList = testPages.revision("ACME-TP-0001", validRevPage, 25, null, null, "/tests/plans?project=P1");
        assertThat(revFromList.attributes().get("backHref")).isEqualTo("/tests/plans?project=P1");

        PageModel rawRevPage = PageModel.of(Map.of("projectId", 99, "diffsPage", "none"));
        PageModel revFallback = testPages.revision("ACME-TP-0001", rawRevPage, null, null, null, "/other");
        assertThat(revFallback.attributes().get("backHref")).isEqualTo("/tests/plans");

        // runDetail: unmetOnly=true vs false, from=/tests/runs vs fallback, non-String projectId.
        PageModel validRunPage = PageModel.of(Map.of("projectId", "P1", "resultsPage",
                new Page<>(List.of(), false, null)));
        PageModel rdFiltered = testPages.runDetail("ACME-TR-0001",
                new RunResultsFilter(true, null, null, 25, null, null, "/tests/runs?project=P1"), validRunPage);
        assertThat(rdFiltered.attributes().get("backHref")).isEqualTo("/tests/runs?project=P1");
        assertThat(rdFiltered.attributes().get("hasFilters")).isEqualTo(true);

        PageModel rawRunPage = PageModel.of(Map.of("projectId", 7));
        PageModel rdUnfiltered = testPages.runDetail("ACME-TR-0001",
                new RunResultsFilter(false, null, "q", 25, null, null, "/bad"), rawRunPage);
        assertThat(rdUnfiltered.attributes().get("backHref")).isEqualTo("/tests/runs");
        assertThat(rdUnfiltered.attributes().get("hasFilters")).isEqualTo(true);

        PageModel rdNoFilters = testPages.runDetail("ACME-TR-0001",
                new RunResultsFilter(false, null, null, null, null, null, null), rawRunPage);
        assertThat(rdNoFilters.attributes().get("hasFilters")).isEqualTo(false);

        // Flash keys for both decision branches.
        assertThat(testPages.planDecisionFlashKey("PUBLISHED")).isEqualTo("tests.plans.published");
        assertThat(testPages.planDecisionFlashKey("ABANDONED")).isEqualTo("tests.plans.abandoned");
        assertThat(testPages.waiverDecisionFlashKey("APPROVED")).isEqualTo("tests.waivers.approved");
        assertThat(testPages.waiverDecisionFlashKey("REJECTED")).isEqualTo("tests.waivers.rejected");

        // plansRedirect: with project+milestone, project only, neither.
        assertThat(testPages.plansRedirect(new WaiverDecisionOutcome("P1", "M1", "APPROVED")))
                .isEqualTo("redirect:/tests/plans?project=P1&milestoneId=M1#waivers-section");
        assertThat(testPages.plansRedirect(new WaiverDecisionOutcome(null, null, "REJECTED")))
                .isEqualTo("redirect:/tests/plans#waivers-section");

        // TestsController.PlansFilter.forReturn and decideWaiver failure callback lambda.
        PlansFilter ret = PlansFilter.forReturn("P1", "M1");
        assertThat(ret.project()).isEqualTo("P1");
        assertThat(ret.milestoneId()).isEqualTo("M1");

        TestScreens screens = mock(TestScreens.class);
        AtomicReference<PageModel> recoveredPage = new AtomicReference<>();
        Pages pages = new Pages(mock(SessionNames.class)) {
            @Override
            public <T> FailurePage<T> failureFrom(jakarta.servlet.http.HttpServletRequest req, String view,
                    Function<T, PageModel> present) {
                return page -> recoveredPage.set(present.apply(page.get()));
            }
        };
        TestsController controller = new TestsController(screens, testPages, pages);
        OwnerIdentity owner = new OwnerIdentity("owner");
        PlansView fakeView = new PlansView(new ProjectChoice(List.of(), "P1"), true, Map.of(),
                new Page<>(List.of(), false, null), new Page<>(List.of(), false, null), null);
        org.mockito.ArgumentCaptor<FailurePage<PlansView>> failureCaptor = org.mockito.ArgumentCaptor.captor();
        when(screens.decideWaiver(eq(owner), any(), failureCaptor.capture()))
                .thenReturn(new WaiverDecisionOutcome("P1", "M1", "APPROVED"));
        MockHttpServletRequest request = new MockHttpServletRequest();
        RedirectAttributesModelMap flash = new RedirectAttributesModelMap();
        String viewName = controller.decideWaiver("w1", "APPROVED", 0L, "ok", "op1", "P1", "M1", owner, request, flash);
        assertThat(viewName).isEqualTo("redirect:/tests/plans?project=P1&milestoneId=M1#waivers-section");
        assertThat(flash.getFlashAttributes().get("flashKey")).isEqualTo("tests.waivers.approved");
        failureCaptor.getValue().show(() -> fakeView);
        assertThat(recoveredPage.get().attributes()).containsEntry("testsEnabled", true);
    }
}
