// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.read;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import org.veridger.application.read.TestReadService.PartRow;
import org.veridger.application.read.TestReadService.Query;
import org.veridger.application.read.TestReadService.ResultRow;
import org.veridger.application.read.TestReadService.RunRow;
import org.veridger.application.read.TestReadService.View;
import org.veridger.application.tests.CoverageReads;
import org.veridger.application.write.TestMilestones;
import org.veridger.database.repository.TestCaseRepository;
import org.veridger.database.repository.TestRunRepository;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.LookupException;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.rule.CodeCoverage;
import org.veridger.domain.rule.TestCaseResult;
import org.veridger.domain.rule.TestOutcome;
import org.veridger.domain.value.PageCursor;
import org.veridger.domain.value.TestRunId;

/**
 * The views of {@code ledger_tests} on test runs: the runs of a milestone and one run.
 * It reads in the transaction of its caller.
 */
@Component
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
public class TestRunReads {

    /** The parts of a result that did not pass that a page of results shows; the rest are counted. */
    private static final int UNMET_PARTS_SHOWN = 5;

    private final TestMilestones milestones;
    private final TestRunRepository runs;
    private final CoverageReads coverages;
    private final TestCaseRepository caseRepo;
    private final Cursors cursors;

    View runList(String project, Query q, int limit) {
        TestMilestones.Milestone milestone = milestones.milestone(project, q.milestoneId(), q.milestone());
        TestViewPages.Filter filter = TestViewPages.Filter.of(project, milestone.id(), "runs", null, false);
        long before = cursors.decode(q.cursor(), PageCursor.Kind.TESTS, filter).map(Cursors.Position::number)
                .orElse(Long.MAX_VALUE);
        List<TestRunRepository.Run> rows = runs.runPage(project, milestone.id(), before, limit + 1);
        Map<String, CodeCoverage> measured = coverages.ofRuns(rows.stream().map(TestRunRepository.Run::id).toList());
        Page<RunRow> page = TestViewPages.page(cursors, rows, limit, filter, r -> runRow(r, measured.get(r.id())),
                r -> Long.toString(r.runNo()));
        return new View("runs", project, milestone.id(), null, null, null, null, page.items(), null, null,
                page.truncated(), page.nextCursor(), null, null, coverages.ofMilestone(project, milestone.id()), null, null, 0);
    }

    View run(String project, @Nullable String id, boolean unmetOnly, int limit, @Nullable String cursor) {
        if (id == null) {
            throw ValidationException.invalid("id", ValidationReason.REQUIRED);
        }
        String runId = TestRunId.of(id).value();
        TestRunRepository.Run run = runs.run(runId).filter(r -> Objects.equals(r.projectId(), project))
                .orElseThrow(() -> new LookupException(LookupCode.NOT_FOUND, List.of("test_run", runId)));
        TestViewPages.Filter filter = TestViewPages.Filter.of(project, run.milestoneId(), "run", runId, unmetOnly);
        String after = cursors.decode(cursor, PageCursor.Kind.TESTS, filter).map(Cursors.Position::id).orElse("");
        List<TestRunRepository.Result> rows = runs.resultPage(runId, after, unmetOnly, limit + 1);
        List<String> caseIds = rows.stream().map(TestRunRepository.Result::caseId).toList();
        Map<String, TestCaseRepository.Case> cases = caseRepo.cases(caseIds);
        Map<String, TestCaseResult> results = runs.resultsAmong(runId, caseIds);
        Page<ResultRow> page = TestViewPages.page(cursors, rows, limit, filter, r -> {
            TestCaseRepository.Case c = cases.get(r.caseId());
            return resultRow(r.caseId(), c, results.get(r.caseId()));
        }, TestRunRepository.Result::caseId);
        return new View("run", project, run.milestoneId(), null, null, runRow(run, coverages.ofRuns(List.of(runId)).get(runId)),
                null, null, page.items(), null, page.truncated(), page.nextCursor(), null, null, null, null, null, 0);
    }

    private static ResultRow resultRow(String caseId, TestCaseRepository.@Nullable Case c, TestCaseResult result) {
        // the message of the case says it all when its test gave one result
        List<PartRow> unmet = result.partCount() == 1 ? List.of()
                : result.parts().stream().filter(part -> part.outcome() != TestOutcome.PASS)
                        .map(part -> new PartRow(part.variant(), part.name(), part.outcome().name(), part.flaky(),
                                part.durationMs(), part.message()))
                        .toList();
        List<PartRow> shown = unmet.stream().limit(UNMET_PARTS_SHOWN).toList();
        return new ResultRow(caseId, c == null ? null : c.kindCode(), c == null ? null : c.title(),
                result.outcome().name(), result.flaky(), result.attempts(), result.durationMs(), result.message(),
                result.partCount(), shown, unmet.size() - shown.size());
    }

    private static RunRow runRow(TestRunRepository.Run r, @Nullable CodeCoverage coverage) {
        return new RunRow(r.id(), r.runNo(), r.runKey(), r.environment(), r.source().name(), r.state().name(),
                r.pass(), r.fail(), r.error(), r.skip(), r.flaky(), r.createdBy(), r.createdAt(), r.publishedAt(), coverage);
    }
}
