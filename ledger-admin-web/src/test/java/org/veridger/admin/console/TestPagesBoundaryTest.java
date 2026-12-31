// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AutoClose;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.admin.AdminTestBeans;
import org.veridger.admin.console.TestsController.RunResultsFilter;
import org.veridger.application.admin.PageModel;
import org.veridger.application.read.Page;

@VeridgerKind("UNIT")
class TestPagesBoundaryTest {

    @AutoClose
    private final AdminTestBeans beans = new AdminTestBeans();

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5813")
    @Test
    void testPagesDetailFallbacksFlashKeysRedirectsAndControllerWaiverFailureCallback() {
        TestPages testPages = beans.open(givens -> {
        }, ConsoleTestBeans.Tests.class).getBean(TestPages.class);

        // caseDetail: valid /tests?from vs invalid/missing from, non-String project, non-Page resultsPage.
        PageModel validCasePage = PageModel.of(Map.of("testsNavProject", "P1", "resultsPage",
                new Page<>(List.of(), false, "cur-1")));
        PageModel cdFromList = testPages.caseDetail("ACME-TC-UNIT-0001", validCasePage, null, 25, null, null, "/tests?project=P1");
        assertThat(cdFromList.attributes().get("backHref")).isEqualTo("/tests?project=P1");

        PageModel rawCasePage = PageModel.of(Map.of("testsNavProject", 123, "resultsPage", "not-a-page"));
        PageModel cdFallback = testPages.caseDetail("ACME-TC-UNIT-0001", rawCasePage, null, null, null, null, "https://evil.example");
        assertThat(cdFallback.attributes().get("backHref")).isEqualTo("/tests");

        // runDetail: unmetOnly=true vs false, from=the page of a milestone vs another address, non-String projectId.
        PageModel validRunPage = PageModel.of(Map.of("projectId", "P1", "resultsPage",
                new Page<>(List.of(), false, null)));
        PageModel rdFiltered = testPages.runDetail("ACME-TR-0001",
                new RunResultsFilter(true, null, null, 25, null, null, "/milestones/workspace?project=P1&kind=test_run"), validRunPage);
        assertThat(rdFiltered.attributes().get("backHref")).isEqualTo("/milestones/workspace?project=P1&kind=test_run");
        assertThat(rdFiltered.attributes().get("hasFilters")).isEqualTo(true);

        PageModel rawRunPage = PageModel.of(Map.of("projectId", 7));
        PageModel rdUnfiltered = testPages.runDetail("ACME-TR-0001",
                new RunResultsFilter(false, null, "q", 25, null, null, "/bad"), rawRunPage);
        assertThat(rdUnfiltered.attributes().get("backHref")).isNull();
        assertThat(rdUnfiltered.attributes().get("hasFilters")).isEqualTo(true);

        PageModel rdNoFilters = testPages.runDetail("ACME-TR-0001",
                new RunResultsFilter(false, null, null, null, null, null, null), rawRunPage);
        assertThat(rdNoFilters.attributes().get("hasFilters")).isEqualTo(false);
    }
}
