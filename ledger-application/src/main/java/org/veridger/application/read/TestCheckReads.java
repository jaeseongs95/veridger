// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.read;

import java.util.List;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.veridger.application.read.TestReadService.PurposeCaseRow;
import org.veridger.application.read.TestReadService.PurposeRow;
import org.veridger.application.read.TestReadService.Query;
import org.veridger.application.read.TestReadService.View;
import org.veridger.application.tests.PurposeChecks;
import org.veridger.application.tests.RecordChecks;
import org.veridger.application.write.TestMilestones;
import org.veridger.domain.value.VisibleText;

/**
 * The views of {@code ledger_tests} on how far a project is checked: its purposes and the coverage of its records. It reads in
 * the transaction of its caller.
 */
@Component
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
public class TestCheckReads {

    private final TestMilestones milestones;
    private final PurposeChecks purposeChecks;
    private final RecordChecks recordChecks;

    /**
     * The purposes of the project; with a milestone, the confirmed ones as they stand there, the ones not checked first. A project
     * has few purposes, so they come in one page.
     */
    View purposes(String project, Query q) {
        boolean named = !VisibleText.isBlank("milestone_id", q.milestoneId()) || !VisibleText.isBlank("milestone", q.milestone());
        if (!named) {
            List<PurposeRow> rows = purposeChecks.ofProject(project).stream().map(p -> new PurposeRow(p.id(), p.text(),
                    p.state().name(), p.proposedText(), p.version(), null, List.of(), List.of())).toList();
            return new View("purposes", project, null, null, null, null, null, null, null, null, false, null, null, null, null,
                    rows, null, 0);
        }
        String milestoneId = milestones.milestone(project, q.milestoneId(), q.milestone()).id();
        List<PurposeRow> rows = purposeChecks.ofMilestone(project, milestoneId).stream().map(c -> new PurposeRow(
                c.purpose().id(), c.purpose().text(), c.purpose().state().name(), c.purpose().proposedText(),
                c.purpose().version(), c.standing().name(), purposeCases(c.endToEnd()), purposeCases(c.reference()))).toList();
        return new View("purposes", project, milestoneId, null, null, null, null, null, null, null, false, null, null, null, null,
                rows, null, 0);
    }

    /**
     * How far the records are checked: with a milestone its issues, specifications and tasks, without one the records of the
     * project that belong to no milestone.
     */
    View recordCoverage(String project, Query q) {
        boolean named = !VisibleText.isBlank("milestone_id", q.milestoneId()) || !VisibleText.isBlank("milestone", q.milestone());
        String milestoneId = named ? milestones.milestone(project, q.milestoneId(), q.milestone()).id() : null;
        RecordChecks.Coverage found = milestoneId == null ? recordChecks.project(project)
                : recordChecks.milestone(project, milestoneId);
        return new View("coverage", project, milestoneId, null, null, null, null, null, null, null, false, null, null, null,
                null, null, found, 0);
    }

    private static List<PurposeCaseRow> purposeCases(List<PurposeChecks.Check> checks) {
        return checks.stream().map(c -> new PurposeCaseRow(c.caseId(), c.title(), c.kind(), c.bypass(),
                c.standing() == null ? null : c.standing().token(), c.commit(), c.at(), c.otherCommit())).toList();
    }
}
