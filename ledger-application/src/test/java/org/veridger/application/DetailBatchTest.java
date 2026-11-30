// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.stream.IntStream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.application.read.DetailService;
import org.veridger.application.read.DetailService.CaseView;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.MergeFixture;
import org.veridger.application.support.Scenario;
import org.veridger.application.write.RecordCaseCommand;
import org.veridger.application.write.RecordCaseService;
import org.veridger.application.write.WriteResult.SaveResult;

/**
 * T-0024 and T-0015: the details are read by kind, one statement for each kind of row, and the result is the one that
 * the reading of each id alone gives (the cases of a merge chain in their order, the number of statements).
 */
@LedgerServiceTest
class DetailBatchTest {

    private static void observe(Scenario s, String issue, String observation, String observedAt) {
        s.bean(RecordCaseService.class).recordCase(Scenario.AUTHOR, new RecordCaseCommand(Scenario.uuid(), issue,
                observation, Scenario.REASON, null, null, observedAt));
    }

    /** A chain d into c into b into a: one case on each, the ones of b and c observed at the same instant. */
    private static List<String> chain(Scenario s, String tag) {
        SaveResult a = s.newIssue(tag + " a");
        SaveResult b = s.newIssue(tag + " b");
        SaveResult c = s.newIssue(tag + " c");
        SaveResult d = s.newIssue(tag + " d");
        observe(s, b.id(), tag + " b1", "2026-11-05T08:00:00Z");
        observe(s, c.id(), tag + " c1", "2026-11-05T08:00:00Z");
        observe(s, a.id(), tag + " a1", "2026-11-05T09:00:00Z");
        observe(s, d.id(), tag + " d1", "2026-11-05T12:00:00Z");
        MergeFixture.merge(s, d.id(), 1, c.id());
        MergeFixture.merge(s, c.id(), 1, b.id());
        MergeFixture.merge(s, b.id(), 1, a.id());
        return List.of(a.id(), b.id(), c.id(), d.id());
    }

    private static List<String> order(List<CaseView> cases) {
        return cases.stream().map(c -> c.source() + ":" + c.issue()).toList();
    }

    @Test
    @DisplayName("T0024-01: the cases of an issue and of the issues merged into it, down a chain of depth three, are in the order of the observed instant, the case id and the issue, and a merged symptom has its own place")
    void casesOfAMergeChain(Scenario s) {
        List<String> ids = chain(s, "x");
        String a = ids.get(0);
        String b = ids.get(1);
        String c = ids.get(2);
        String d = ids.get(3);
        DetailService service = s.bean(DetailService.class);

        List<CaseView> ofA = service.issue(a).cases();

        assertThat(order(ofA)).containsExactly("case:" + b, "case:" + c, "case:" + a, "merged_symptom:" + b,
                "merged_symptom:" + c, "merged_symptom:" + d, "case:" + d);
        assertThat(ofA).filteredOn(v -> "case".equals(v.source())).extracting(CaseView::observation)
                .containsExactly("x b1", "x c1", "x a1", "x d1");
        assertThat(ofA).filteredOn(v -> "merged_symptom".equals(v.source())).extracting(CaseView::caseId)
                .containsOnlyNulls();
        assertThat(order(service.issue(b).cases())).containsExactly("case:" + b, "case:" + c,
                "merged_symptom:" + c, "merged_symptom:" + d, "case:" + d);
        assertThat(service.issue(d).cases()).extracting(CaseView::observation).containsExactly("x d1");
    }

    /** An issue with {@code merged} issues merged into it directly, each of them with a case. */
    private static String flat(Scenario s, String tag, int merged) {
        SaveResult root = s.newIssue(tag + " root");
        List<SaveResult> sources = IntStream.rangeClosed(1, merged).mapToObj(n -> s.newIssue(tag + " " + n)).toList();
        for (SaveResult source : sources) {
            observe(s, source.id(), "on " + source.id(), null);
        }
        sources.forEach(source -> MergeFixture.merge(s, source.id(), 1, root.id()));
        return root.id();
    }

    private static int statementsOfDetail(Scenario s, String issue) {
        s.ctx().spy().clear();
        List<CaseView> cases = s.bean(DetailService.class).issue(issue).cases();
        assertThat(cases).filteredOn(v -> "merged_symptom".equals(v.source())).isNotEmpty();
        return s.ctx().spy().statements().size();
    }

    @Test
    @DisplayName("T0024-02: the number of statements of the cases does not follow the number of issues merged into the issue (one source, or six)")
    void statementsDoNotFollowTheSources(Scenario s) {
        String one = flat(s, "one", 1);
        String six = flat(s, "six", 6);

        int forOne = statementsOfDetail(s, one);
        int forSix = statementsOfDetail(s, six);

        assertThat(forOne).isPositive();
        assertThat(forSix).as("statements with 6 merged issues, against %s with 1", forOne).isEqualTo(forOne);
    }
}
