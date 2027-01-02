// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.read;

import java.util.List;
import java.util.Map;
import java.util.Set;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import org.veridger.application.read.TestReadService.GapRow;
import org.veridger.application.read.TestReadService.LinksRow;
import org.veridger.application.read.TestReadService.Query;
import org.veridger.application.read.TestReadService.View;
import org.veridger.application.tests.LaterPasses;
import org.veridger.application.tests.TestStandings;
import org.veridger.application.write.TestMilestones;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.rule.TestStanding;
import org.veridger.domain.rule.TestTally;
import org.veridger.domain.value.IdOrder;
import org.veridger.domain.value.PageCursor;

/**
 * The views of {@code ledger_tests} that page through where cases stand: the gaps of a milestone and the links of a record. It
 * reads in the transaction of its caller.
 */
@Component
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
public class TestStandingReads {

    private final TestMilestones milestones;
    private final TestStandings standings;
    private final LaterPasses laterPasses;
    private final LinkReads linkReads;
    private final CaseRows caseRows;
    private final Cursors cursors;

    View gaps(String project, Query q, int limit) {
        TestMilestones.Milestone milestone = milestones.milestone(project, q.milestoneId(), q.milestone());
        TestViewPages.Filter filter = TestViewPages.Filter.of(project, milestone.id(), "gaps", null, false);
        String after = cursors.decode(q.cursor(), PageCursor.Kind.TESTS, filter).map(Cursors.Position::id).orElse("");
        // a case that a later milestone met is no gap any more; that many more are asked for, so the page is still filled
        Set<String> later = laterPasses.metLater(project, milestone.id());
        List<Map.Entry<String, TestStanding>> unmet = standings
                .unmetByNumber(project, milestone.id(), after, limit + 1 + later.size()).stream()
                .filter(c -> !later.contains(c.caseId())).limit(limit + 1L)
                .map(c -> Map.entry(c.caseId(), c.standing())).toList();
        Page<GapRow> page = TestViewPages.page(cursors, unmet, limit, filter, caseRows.gapRows(project, unmet), Map.Entry::getKey);
        return new View("gaps", project, milestone.id(), standings.tally(project, milestone.id()), null, null, null, null, null,
                page.items(), page.truncated(), page.nextCursor(), null, null, null, null, null, later.size());
    }

    View links(String project, @Nullable String id, int limit, @Nullable String cursor) {
        if (id == null) {
            throw ValidationException.invalid("id", ValidationReason.REQUIRED);
        }
        LinkReads.Links links = linkReads.of(project, id);
        LinksRow row = links.row();
        String milestoneId = row.milestoneId();
        if (milestoneId == null) {
            return new View("links", project, null, TestTally.EMPTY, null, null, null, null, null, List.of(),
                    false, null, row, null, null, null, null, 0);
        }
        TestViewPages.Filter filter = TestViewPages.Filter.of(project, milestoneId, "links", row.id(), false);
        String after = cursors.decode(cursor, PageCursor.Kind.TESTS, filter).map(Cursors.Position::id).orElse("");
        Map<String, TestStanding> inScope = links.standings();
        List<Map.Entry<String, TestStanding>> rows = inScope.entrySet().stream()
                .filter(e -> IdOrder.BY_NUMBER.compare(e.getKey(), after) > 0)
                .sorted(Map.Entry.comparingByKey(IdOrder.BY_NUMBER)).limit(limit + 1L).toList();
        Page<GapRow> page = TestViewPages.page(cursors, rows, limit, filter, caseRows.gapRows(project, rows), Map.Entry::getKey);
        return new View("links", project, milestoneId,
                TestTally.of(inScope.values()), null, null, null, null, null,
                page.items(), page.truncated(), page.nextCursor(), row, null, null, null, null, 0);
    }
}
