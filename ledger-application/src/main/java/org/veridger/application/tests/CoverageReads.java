// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.tests;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Collection;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import org.veridger.application.admin.ProjectAttributeService;
import org.veridger.database.repository.TestRunCoverageRepository.OfMilestone;
import org.veridger.database.repository.TestRunCoverageRepository;
import org.veridger.domain.model.ProjectAttributes;
import org.veridger.domain.rule.CodeCoverage;
import org.veridger.domain.rule.CoverageStanding;

/**
 * The code coverage of runs and milestones, for the reads of the MCP server and the pages of the admin web alike. It opens no
 * transaction: the read that asks holds it.
 */
@Component
@RequiredArgsConstructor
public class CoverageReads {

    /** The coverage of the latest published run of a milestone that reported one. */
    public record RunCoverage(String milestoneId, String milestoneName, String runId, Instant publishedAt, CodeCoverage coverage) {

        static RunCoverage of(OfMilestone row) {
            return new RunCoverage(row.milestoneId(), row.milestoneName(), row.runId(), row.publishedAt(), row.coverage());
        }
    }

    /**
     * The code coverage of a milestone.
     *
     * @param latest   that of the latest published run that reported one, or null
     * @param previous that of the nearest earlier milestone that has one, or null; it is read only beside {@code latest}
     */
    public record MilestoneCoverage(CoverageStanding standing, @Nullable Integer lineMinimum, @Nullable Integer branchMinimum,
            @Nullable RunCoverage latest, @Nullable RunCoverage previous) {

        /** By how many percentage points the lines that ran changed since the earlier milestone, or null without the two. */
        public @Nullable BigDecimal lineChange() {
            return latest == null || previous == null ? null
                    : change(latest.coverage().lines(), previous.coverage().lines());
        }

        /** The same of the branches. */
        public @Nullable BigDecimal branchChange() {
            return latest == null || previous == null ? null
                    : change(latest.coverage().branches(), previous.coverage().branches());
        }

        private static @Nullable BigDecimal change(CodeCoverage.Part now, CodeCoverage.Part before) {
            BigDecimal percent = now.percent();
            BigDecimal earlier = before.percent();
            return percent == null || earlier == null ? null : percent.subtract(earlier);
        }
    }

    private final TestRunCoverageRepository coverages;
    private final ProjectAttributeService attributes;

    /** The coverage of the milestone, or null when no run reported one and the project sets no minimum. */
    public @Nullable MilestoneCoverage ofMilestone(String project, String milestoneId) {
        ProjectAttributes settings = attributes.of(project);
        Integer lines = settings.coverageLineMinimum();
        Integer branches = settings.coverageBranchMinimum();
        RunCoverage latest = coverages.latest(project, milestoneId).map(RunCoverage::of).orElse(null);
        CoverageStanding standing = CoverageStanding.of(latest == null ? null : latest.coverage(), lines, branches);
        if (latest == null) {
            return standing == CoverageStanding.NO_MINIMUM ? null
                    : new MilestoneCoverage(standing, lines, branches, null, null);
        }
        return new MilestoneCoverage(standing, lines, branches, latest,
                coverages.latestBefore(project, milestoneId).map(RunCoverage::of).orElse(null));
    }

    /** The coverages of those runs that reported one. */
    public Map<String, CodeCoverage> ofRuns(Collection<String> runIds) {
        return coverages.ofRuns(runIds);
    }
}
