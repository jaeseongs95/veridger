// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.servlet.mvc.support.RedirectAttributesModelMap;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.admin.console.TestsController.RunResultsFilter;
import org.veridger.admin.console.TestsController.WaiversFilter;
import org.veridger.application.admin.ChoiceLists.ProjectChoice;
import org.veridger.application.admin.FailurePage;
import org.veridger.application.admin.PageModel;
import org.veridger.application.admin.TestScreens;
import org.veridger.application.admin.TestScreens.ListView;
import org.veridger.application.admin.TestScreens.WaiverDecisionOutcome;
import org.veridger.application.admin.TestScreens.WaiverItemView;
import org.veridger.application.read.Page;
import org.veridger.domain.rule.TestCaseState;
import org.veridger.domain.rule.TestOutcome;
import org.veridger.domain.rule.TestRunSource;
import org.veridger.domain.rule.TestRunState;
import org.veridger.domain.rule.TestStanding;
import org.veridger.domain.rule.TestWaiverState;
import org.veridger.domain.value.OwnerIdentity;

@VeridgerKind("UNIT")
class TestPagesBoundaryTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5813")
    @Test
    void testPagesBadgeClassPreviewDetailFallbacksFlashKeysRedirectsAndControllerWaiverFailureCallback() {
        TestPages testPages = new TestPages(new Links());

        // badgeClass: blank/null and unknown tokens fall back to neutral, known tokens map to modifier classes.
        assertThat(testPages.badgeClass(null)).isEqualTo("badge badge-neutral");
        assertThat(testPages.badgeClass("   ")).isEqualTo("badge badge-neutral");
        assertThat(testPages.badgeClass("UNKNOWN_STATE")).isEqualTo("badge badge-neutral");
        assertThat(testPages.badgeClass("PASS")).isEqualTo("badge badge-PASS");
        // every constant of the test enums the screens show has a badge; a token no enum has is neutral
        for (Class<? extends Enum<?>> shown : List.of(TestOutcome.class, TestStanding.class, TestRunState.class,
                TestRunSource.class, TestCaseState.class, TestWaiverState.class)) {
            for (Enum<?> token : shown.getEnumConstants()) {
                assertThat(testPages.badgeClass(token.name())).as(token.getDeclaringClass().getSimpleName() + "." + token)
                        .isNotEqualTo("badge badge-neutral");
            }
        }
        assertThat(testPages.badgeClass("ABANDONED")).isEqualTo("badge badge-CANCELLED");
        assertThat(testPages.badgeClass("ENABLED")).isEqualTo("badge badge-neutral");

        // textPreview: strips Markdown syntax, collapses whitespace, and clips at 80 code points without splitting surrogates.
        assertThat(testPages.textPreview(null)).isEmpty();
        assertThat(testPages.textPreview("   ")).isEmpty();
        assertThat(testPages.textPreview("Line 1\n  Line 2")).isEqualTo("Line 1 Line 2");
        assertThat(testPages.textPreview("## **Bold** and `code` [link](https://example.com)")).isEqualTo("Bold and code link");
        assertThat(testPages.textPreview("> Quote\n- Item\n1. First\n![alt](https://example.com/a.png) __u__ ~~s~~ *i* _j_ snake_case_id ``span``"))
                .isEqualTo("Quote Item First alt u s i j snake_case_id span");
        assertThat(testPages.textPreview("   **  ")).isEqualTo("**");
        assertThat(testPages.textPreview("![a".repeat(2000))).startsWith("![a![a");
        assertThat(testPages.textPreview("[a".repeat(2000))).startsWith("[a[a");
        assertThat(testPages.textPreview("`".repeat(4000))).startsWith("`");
        assertThat(testPages.textPreview("**a".repeat(2000))).startsWith("aaa");
        assertThat(testPages.textPreview("*a".repeat(2000))).startsWith("aaa");
        assertThat(testPages.textPreview("A".repeat(100))).isEqualTo("A".repeat(80) + "…");
        String emoji80 = "\uD83D\uDE00".repeat(80);
        String emoji81 = "\uD83D\uDE00".repeat(81);
        String emoji100 = "\uD83D\uDE00".repeat(100);
        assertThat(testPages.textPreview(emoji80)).isEqualTo(emoji80);
        assertThat(testPages.textPreview(emoji81)).isEqualTo(emoji80 + "…");
        String clipped100 = testPages.textPreview(emoji100);
        assertThat(clipped100).isEqualTo(emoji80 + "…");
        assertThat(clipped100.codePointCount(0, clipped100.length())).isEqualTo(81);
        for (int i = 0; i < clipped100.length(); i++) {
            char c = clipped100.charAt(i);
            if (Character.isHighSurrogate(c)) {
                assertThat(i + 1).isLessThan(clipped100.length());
                assertThat(Character.isLowSurrogate(clipped100.charAt(i + 1))).isTrue();
                i++;
            } else {
                assertThat(Character.isLowSurrogate(c)).isFalse();
            }
        }

        // caseDetail: valid /tests?from vs invalid/missing from, non-String project, non-Page resultsPage.
        PageModel validCasePage = PageModel.of(Map.of("testsNavProject", "P1", "resultsPage",
                new Page<>(List.of(), false, "cur-1")));
        PageModel cdFromList = testPages.caseDetail("ACME-TC-UNIT-0001", validCasePage, 25, null, null, "/tests?project=P1");
        assertThat(cdFromList.attributes().get("backHref")).isEqualTo("/tests?project=P1");

        PageModel rawCasePage = PageModel.of(Map.of("testsNavProject", 123, "resultsPage", "not-a-page"));
        PageModel cdFallback = testPages.caseDetail("ACME-TC-UNIT-0001", rawCasePage, null, null, null, "https://evil.example");
        assertThat(cdFallback.attributes().get("backHref")).isEqualTo("/tests");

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

        // Flash keys for waiver decisions.
        assertThat(testPages.waiverDecisionFlashKey("APPROVED")).isEqualTo("tests.waivers.approved");
        assertThat(testPages.waiverDecisionFlashKey("REJECTED")).isEqualTo("tests.waivers.rejected");

        // waiversRedirect: with project+milestone, project only, neither, with/without fragment.
        assertThat(testPages.waiversRedirect("P1", "M1", true))
                .isEqualTo("redirect:/tests/waivers?project=P1&milestoneId=M1#waivers-section");
        assertThat(testPages.waiversRedirect("P1", null, false))
                .isEqualTo("redirect:/tests/waivers?project=P1");
        assertThat(testPages.waiversRedirect(null, null, true))
                .isEqualTo("redirect:/tests/waivers#waivers-section");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7317")
    @Test
    @DisplayName("a decided waiver goes back to the waivers of its milestone, and a refused decision shows that page again")
    void aWaiverDecisionGoesBackToTheWaiversOfItsMilestone() {
        WaiversFilter ret = WaiversFilter.forReturn("P1", "M1");
        assertThat(ret.project()).isEqualTo("P1");
        assertThat(ret.milestoneId()).isEqualTo("M1");

        TestScreens screens = mock(TestScreens.class);
        AtomicReference<@Nullable PageModel> recoveredPage = new AtomicReference<>();
        TestsController controller = new TestsController(screens, new TestPages(new Links()),
                pagesRecoveringInto(recoveredPage));
        OwnerIdentity owner = new OwnerIdentity("owner");
        ListView<WaiverItemView> fakeView = new ListView<>(new ProjectChoice(List.of(), "P1"), true, Map.of(),
                new Page<>(List.of(), false, null), List.of());
        org.mockito.ArgumentCaptor<FailurePage<ListView<WaiverItemView>>> failureCaptor =
                org.mockito.ArgumentCaptor.captor();
        when(screens.decideWaiver(eq(owner), any(), anyInt(), failureCaptor.capture()))
                .thenReturn(new WaiverDecisionOutcome("P1", "M1", "APPROVED"));
        MockHttpServletRequest request = new MockHttpServletRequest();
        RedirectAttributesModelMap flash = new RedirectAttributesModelMap();
        String viewName = controller.decideWaiver("w1", "APPROVED", 0L, "ok", "op1", "P1", "M1", owner, request, flash);
        assertThat(viewName).isEqualTo("redirect:/tests/waivers?project=P1&milestoneId=M1#waivers-section");
        assertThat(flash.getFlashAttributes().get("flashKey")).isEqualTo("tests.waivers.approved");
        failureCaptor.getValue().show(() -> fakeView);
        assertThat(Objects.requireNonNull(recoveredPage.get()).attributes()).containsEntry("testsEnabled", true);
    }

    /** Pages that hand the page of a refused form, which marks its reason, to {@code recoveredPage}. */
    private static Pages pagesRecoveringInto(AtomicReference<@Nullable PageModel> recoveredPage) {
        return new Pages(mock(SessionNames.class), new SafeMarkdown()) {
            @Override
            public <T> FailurePage<T> failureFrom(jakarta.servlet.http.HttpServletRequest req, String view,
                    Map<String, String> inputs, Function<T, PageModel> present) {
                assertThat(inputs).containsEntry("reason", "reason");
                return page -> recoveredPage.set(present.apply(page.get()));
            }
        };
    }
}
