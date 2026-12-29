// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

import java.util.List;
import java.util.Map;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import org.veridger.application.read.Cursors;
import org.veridger.database.repository.TestRunRepository;
import org.veridger.domain.rule.TestOutcome;
import org.veridger.domain.value.PageCursor;

/** The pages of the published results of one test case, the newest run first. It reads in the transaction of its caller. */
@Component
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
public class CaseResultPages {

    /** What a cursor of the results of a case belongs to, so that one of another list, case or outcome is refused. */
    private record ResultsOfCase(String list, String caseId) {
    }

    /** One page of results, each with its run, where the next one starts, and how many there are in all. */
    record ResultPage(List<Map.Entry<TestRunRepository.Run, TestRunRepository.Result>> rows, boolean truncated,
            @Nullable String nextCursor, long matchingCount) {
    }

    private final TestRunRepository runs;
    private final Cursors cursors;

    /** A page of the results of a case, only those with {@code outcome} when one is given. */
    ResultPage page(String project, String caseId, @Nullable TestOutcome outcome, int limit, @Nullable String cursor) {
        ResultsOfCase key = new ResultsOfCase(outcome == null ? "case_results" : "case_results_" + outcome.name(), caseId);
        long beforeRunNo = cursors.decode(cursor, PageCursor.Kind.TESTS, key).map(Cursors.Position::number)
                .orElse(Long.MAX_VALUE);
        List<Map.Entry<TestRunRepository.Run, TestRunRepository.Result>> found = outcome == null
                ? runs.caseResultsPage(project, caseId, beforeRunNo, limit + 1)
                : runs.caseResultsPage(project, caseId, outcome, beforeRunNo, limit + 1);
        boolean truncated = found.size() > limit;
        List<Map.Entry<TestRunRepository.Run, TestRunRepository.Result>> rows = truncated
                ? found.subList(0, limit) : found;
        String next = truncated ? cursors.encode(PageCursor.Kind.TESTS, key, null,
                Long.toString(rows.getLast().getKey().runNo())) : null;
        return new ResultPage(rows, truncated, next, runs.caseResultCount(project, caseId, outcome));
    }
}
