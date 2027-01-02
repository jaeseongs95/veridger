// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.read;

import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import org.veridger.application.read.TestReadService.CaseRow;
import org.veridger.application.read.TestReadService.Query;
import org.veridger.application.read.TestReadService.TagRow;
import org.veridger.application.read.TestReadService.View;
import org.veridger.application.tests.LaterPasses;
import org.veridger.application.tests.TestStandings;
import org.veridger.application.write.TestMilestones;
import org.veridger.database.repository.TestCaseRepository;
import org.veridger.database.repository.TestTagRepository;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.LookupException;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.rule.TestCasePriority;
import org.veridger.domain.rule.TestCaseState;
import org.veridger.domain.rule.TestTally;
import org.veridger.domain.value.FilterValues;
import org.veridger.domain.value.PageCursor;
import org.veridger.domain.value.SpecId;
import org.veridger.domain.value.TestCaseId;
import org.veridger.domain.value.TestCaseText;
import org.veridger.domain.value.VisibleText;

/**
 * The views of {@code ledger_tests} on test cases: the catalog, one case and the tags. It reads in the transaction of its
 * caller.
 */
@Component
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
public class TestCaseReads {

    private static final int MAX_CONTAINS = 200;

    private final TestMilestones milestones;
    private final TestCaseRepository caseRepo;
    private final CaseRows caseRows;
    private final TestTagRepository tags;
    private final TestStandings standings;
    private final LaterPasses laterPasses;
    private final Cursors cursors;

    View catalog(String project, Query q, int limit) {
        String contains = VisibleText.text("contains", q.contains(), true, true, MAX_CONTAINS);
        String milestoneId = null;
        if (!VisibleText.isBlank("milestone_id", q.milestoneId()) || !VisibleText.isBlank("milestone", q.milestone())) {
            milestoneId = milestones.milestone(project, q.milestoneId(), q.milestone()).id();
        }
        String kind = VisibleText.isBlank("kind", q.kind()) ? null : TestCaseText.requiredKindCode(q.kind(), "kind");
        TestCaseState state = VisibleText.isBlank("state", q.state()) ? null : TestCaseState.parse("state", q.state());
        TestCasePriority priority = TestCaseText.optionalPriority(q.priority(), "priority");
        String specId = VisibleText.text("spec_id", q.specId(), false, true);
        String tag = VisibleText.text("tag", q.tag(), false, true);
        if (tag != null && tags.find(project, tag).isEmpty()) {
            throw new LookupException(LookupCode.NOT_FOUND, List.of("test_tag", tag));
        }
        TestCaseRepository.CaseFilter wanted = new TestCaseRepository.CaseFilter(milestoneId, FilterValues.one(kind),
                FilterValues.one(state), FilterValues.one(priority), specId == null ? null : SpecId.of(specId).value(),
                FilterValues.one(tag), Boolean.TRUE.equals(q.withoutTest()), contains, Boolean.TRUE.equals(q.unlinked()));
        TestViewPages.Filter filter = new TestViewPages.Filter(project, milestoneId, "catalog", null, wanted, false);
        long after = cursors.decode(q.cursor(), PageCursor.Kind.TESTS, filter).map(Cursors.Position::number).orElse(0L);
        List<TestCaseRepository.Case> rows = caseRepo.casePage(project, wanted, after, limit + 1);
        List<TestCaseRepository.Case> slice = rows.size() > limit ? rows.subList(0, limit) : rows;
        CaseRows.CaseLinks links = caseRows.links(project, slice);
        Page<CaseRow> page = TestViewPages.page(cursors, rows, limit, filter, c -> CaseRows.caseRow(c, links),
                c -> Long.toString(c.caseNo()));
        TestTally tally = milestoneId == null ? null : standings.tally(project, milestoneId);
        return new View("catalog", project, milestoneId, tally, null, null, page.items(), null, null, null,
                page.truncated(), page.nextCursor(), null, null, null, null, null,
                milestoneId == null ? 0 : laterPasses.metLater(project, milestoneId).size());
    }

    View singleCase(String project, @Nullable String id, Set<String> readable) {
        if (id == null) {
            throw ValidationException.invalid("id", ValidationReason.REQUIRED);
        }
        TestCaseRepository.Case found;
        if (TestCaseId.isPreV17Format(id)) {
            found = caseRepo.findByPriorId(id).filter(c -> Objects.equals(c.projectId(), project))
                    .orElseThrow(() -> new LookupException(LookupCode.NOT_FOUND, List.of("test_case", id)));
        } else {
            String canonical = TestCaseId.of(id).value();
            found = caseRepo.findCase(project, canonical)
                    .orElseThrow(() -> new LookupException(LookupCode.NOT_FOUND, List.of("test_case", canonical)));
        }
        Set<String> shown = new HashSet<>(readable);
        shown.add(project);
        return new View("case", project, null, null, caseRows.checked(found, shown), null, null, null,
                null, null, false, null, null, null, null, null, null, 0);
    }

    View tagList(String project, int limit, @Nullable String cursor) {
        TestViewPages.Filter filter = new TestViewPages.Filter(project, null, "tags", null, TestCaseRepository.CaseFilter.ALL,
                false);
        String after = cursors.decode(cursor, PageCursor.Kind.TESTS, filter).map(Cursors.Position::id).orElse("");
        Page<TagRow> page = TestViewPages.page(cursors, tags.page(project, after, limit + 1), limit, filter,
                t -> new TagRow(t.code(), t.name(), t.state().token(), t.version()), TestTagRepository.Tag::code);
        return new View("tags", project, null, null, null, null, null, null, null, null, page.truncated(),
                page.nextCursor(), null, page.items(), null, null, null, 0);
    }
}
