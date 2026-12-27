// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import java.time.Instant;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import org.veridger.application.ci.CiCaller;
import org.veridger.application.history.ChangeSet;
import org.veridger.application.history.HistoryWriter;
import org.veridger.application.tests.TestStandings;
import org.veridger.database.repository.IdAllocator;
import org.veridger.database.repository.TestIngestRepository;
import org.veridger.database.repository.TestRunRepository;
import org.veridger.domain.model.Project;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.HistoryOp;
import org.veridger.domain.rule.TestRunSource;
import org.veridger.domain.rule.TestRunState;
import org.veridger.domain.rule.TestTally;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.TestRunId;

/** Opens the runs of tests and publishes them: the counts, how each case stands from then on, and the one row of the history. */
@Component
@RequiredArgsConstructor
class TestRuns {

    private final WriteTools tools;
    private final IdAllocator ids;
    private final TestRunRepository runs;
    private final TestStandings standings;

    /** A run as it was published, what its milestone counts now, and the history row. */
    record Published(TestRunRepository.Run run, TestTally tally, long historyId) {
    }

    /** What the milestone counts. */
    TestTally tally(String project, String milestone) {
        return TestTally.of(standings.of(project, milestone).values());
    }

    /** Opens a run with the next number of the project. */
    TestRunRepository.Run open(WriteContext ctx, Project project, String milestone, String runKey, String params,
            @Nullable String environment, Instant now) {
        long runNo = ids.nextTestRunNo(project.code());
        CiCaller ci = ctx.ci();
        TestRunRepository.Run run = new TestRunRepository.Run(TestRunId.of(project.code(), runNo).value(), project.id().value(),
                milestone, runNo, runKey, params, environment, source(ctx.author()), ci == null ? null : ci.ciSubject(),
                ci == null ? null : ci.ciRef(), ci == null ? null : ci.ciCommit(), 1, TestRunState.OPEN, null, 0, 0, 0, 0, 0,
                ctx.author().value(), now, null, 0);
        runs.insertRun(run);
        return run;
    }

    /**
     * Publishes a run whose results are stored.
     *
     * @param held the milestone, held before the results were checked
     * @param file the file that the results came from, or none
     */
    Published publish(WriteContext ctx, TestMilestones.Milestone milestone, TestRunRepository.Summary held,
            TestRunRepository.Run run, TestRunRepository.Tally counts, TestIngestRepository.@Nullable Ingest file, Instant now) {
        long seq = runs.nextPublishSeq(held);
        runs.publish(run, seq, counts.pass(), counts.fail(), counts.error(), counts.skip(), counts.flaky(), now);
        runs.applyRun(run.projectId(), milestone.id(), run, seq, now);
        TestTally tally = standings.refreshSummary(run.projectId(), milestone.id());
        ChangeSet changes = ChangeSet.empty()
                .with("milestone", null, milestone.name())
                .with("run_key", null, run.runKey())
                .with("environment", null, run.environment());
        if (file != null) {
            changes = changes.with("file_sha256", null, file.fileSha256()).with("file_format", null, file.format().name());
        }
        changes = changes.with("results", null, Integer.toString(counts.total()))
                .with("pass", null, Integer.toString(counts.pass()))
                .with("fail", null, Integer.toString(counts.fail()))
                .with("error", null, Integer.toString(counts.error()))
                .with("skip", null, Integer.toString(counts.skip()))
                .with("flaky", null, Integer.toString(counts.flaky()));
        long historyId = tools.append(ctx, HistoryWriter.Entry.of(HistoryEntity.TEST_RUN, run.id(), HistoryOp.CREATE, changes)
                .withOwner(run.id()).withProject(run.projectId()).ofMilestone(milestone.id()));
        TestRunRepository.Run published = new TestRunRepository.Run(run.id(), run.projectId(), run.milestoneId(), run.runNo(),
                run.runKey(), run.paramsSha256(), run.environment(), run.source(), run.ciSubject(), run.ciRef(), run.ciCommit(),
                run.expectedShards(), TestRunState.PUBLISHED, seq, counts.pass(), counts.fail(), counts.error(), counts.skip(),
                counts.flaky(), run.createdBy(), run.createdAt(), now, run.version() + 1);
        return new Published(published, tally, historyId);
    }

    /** A run of a CI credential is CI, an OAuth client is OAUTH, and any other author is LOCAL. */
    static TestRunSource source(AuthorId author) {
        if (AuthorId.isCiSessionId(author.value())) {
            return TestRunSource.CI;
        }
        return author.value().startsWith(AuthorId.OAUTH_PREFIX) ? TestRunSource.OAUTH : TestRunSource.LOCAL;
    }
}
