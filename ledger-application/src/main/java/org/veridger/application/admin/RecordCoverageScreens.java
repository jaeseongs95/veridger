// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.veridger.application.tests.RecordChecks;
import org.veridger.application.tests.RecordEvidence;
import org.veridger.application.write.TestMilestones;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.value.Tokens;
import org.veridger.domain.value.VisibleText;

/**
 * The coverage screen of the console: how far the records of a milestone, or the records of a project outside milestones, are
 * checked by their test cases. Every count opens the list of the records it counts, from the same reading, so the two agree.
 */
@Service
@Transactional(readOnly = true)
@RequiredArgsConstructor
public class RecordCoverageScreens {

    /** What a count of the page is made of. */
    public enum Listing {
        /** The records that are not counted. */
        LEFT_OUT,
        /** The latest results that are ignored because they came before their record was returned. */
        RETURNED_RESULTS,
        /** The cases of a record that count. */
        CASES,
        /** The cases of a record that do not count. */
        CASES_LEFT_OUT,
        /** The items of a record without a case. */
        ITEMS_WITHOUT_CASE,
        /** The links of a record to an item that changed. */
        RECHECK,
        /** The items that the text of a record lost. */
        DROPPED_ITEMS
    }

    /**
     * One entry of the list behind a count: the record it belongs to, and the test case or else the text it is, with the state of
     * a record that is left out, and the newest published result of a case.
     */
    public record Entry(String record, String entity, @Nullable String caseId, String text, String state,
            RecordEvidence.@Nullable LastResult last) {
    }

    /**
     * The project, the milestone (none: the records outside milestones), and the kind and standing the list is narrowed to;
     * {@code list} opens what one count is made of, of one {@code record} or of every record of the kind.
     */
    public record CoverageRequest(@Nullable String project, @Nullable String milestone, @Nullable String kind,
            @Nullable String standing, boolean withoutRegression, @Nullable String list, @Nullable String record) {
    }

    /** One record as the page shows it: how many cases, results and items stand behind it, which a list of its own opens. */
    record Line(HistoryEntity kind, String id, String title, RecordChecks.Standing standing, @Nullable Boolean regression,
            @Nullable String waiverReason, int cases, int casesLeftOut, int returnedResults, int itemsWithoutCase,
            int recheck, int droppedItems) {

        static Line of(RecordChecks.Row row) {
            return new Line(row.kind(), row.id(), row.title(), row.standing(), row.regression(), row.waiverReason(),
                    row.cases(), row.casesLeftOut(), row.returnedResults(), row.itemsWithoutCase(), row.recheck(),
                    row.droppedItems());
        }
    }

    /** The records of one kind with how many stand how. */
    record KindLines(HistoryEntity kind, List<Line> rows, Map<RecordChecks.Standing, Integer> counts, int leftOut,
            int returnedResults) {

        static KindLines of(RecordChecks.OfKind of) {
            return new KindLines(of.kind(), of.rows().stream().map(Line::of).toList(), of.counts(), of.leftOut(),
                    of.returnedResults());
        }
    }

    /** The records of every kind that the coverage counts. */
    record Counted(List<KindLines> kinds) {
    }

    /** One of the records that the narrowed list shows. */
    record Shown(HistoryEntity kind, String id) {
    }

    private final ChoiceLists choices;
    private final RecordChecks checks;
    private final TestMilestones milestones;
    private final RecordEvidence evidence;

    /** The page of the coverage. */
    public PageModel coverage(CoverageRequest request) {
        Map<String, @Nullable Object> model = new LinkedHashMap<>();
        ChoiceLists.ProjectMilestone asked = choices.projectAndMilestone(model, request.project(), request.milestone());
        String project = asked.project();
        String milestone = asked.milestone();
        HistoryEntity kind = VisibleText.token(request.kind()).isEmpty() ? null
                : Tokens.parse("kind", request.kind(), HistoryEntity.values());
        RecordChecks.Standing standing = VisibleText.token(request.standing()).isEmpty() ? null
                : Tokens.parseName("standing", request.standing(), RecordChecks.Standing.values());
        model.put("kind", kind == null ? null : kind.token());
        model.put("standing", standing == null ? null : standing.name());
        model.put("withoutRegression", request.withoutRegression());
        Listing listing = VisibleText.token(request.list()).isEmpty() ? null
                : Tokens.parseName("list", request.list(), Listing.values());
        String record = VisibleText.text("record", request.record(), false, true);
        model.put("listing", listing);
        model.put("listedRecord", record);
        RecordChecks.Coverage coverage = project == null || !asked.listed() ? null : milestone == null ? checks.project(project)
                : checks.milestone(project, milestones.milestone(project, null, milestone).id());
        model.put("coverage", coverage == null ? null : new Counted(coverage.kinds().stream().map(KindLines::of).toList()));
        model.put("standings", List.of(RecordChecks.Standing.values()));
        model.put("rows", coverage == null ? List.of() : coverage.kinds().stream().filter(k -> kind == null || k.kind() == kind)
                .flatMap(k -> k.rows().stream()).filter(r -> standing == null || r.standing() == standing)
                .filter(r -> !request.withoutRegression() || Boolean.FALSE.equals(r.regression()))
                .map(r -> new Shown(r.kind(), r.id())).toList());
        model.put("entries", coverage == null || listing == null ? List.of()
                : withLastResults(project, coverage.kinds().stream().filter(k -> kind == null || k.kind() == kind)
                        .flatMap(k -> entries(k, listing, record)).toList()));
        return PageModel.of(model);
    }

    private List<Entry> withLastResults(String project, List<Entry> entries) {
        Map<String, RecordEvidence.LastResult> last = evidence.lastResultsOf(project,
                entries.stream().map(Entry::caseId).filter(Objects::nonNull).distinct().toList());
        return entries.stream().map(e -> e.caseId() == null ? e
                : new Entry(e.record(), e.entity(), e.caseId(), e.text(), e.state(), last.get(e.caseId()))).toList();
    }

    /** What the count {@code listing} of one kind is made of, of one record or of all of them. */
    private static Stream<Entry> entries(RecordChecks.OfKind of, Listing listing, @Nullable String record) {
        if (listing == Listing.LEFT_OUT) {
            return of.left().stream().map(left -> new Entry(left.id(), of.kind().token(), null, left.title(), left.state(), null));
        }
        return of.rows().stream().filter(r -> record == null || Objects.equals(r.id(), record))
                .flatMap(r -> switch (listing) {
                    case RETURNED_RESULTS -> cases(of, r, r.behind().returnedResults());
                    case CASES -> cases(of, r, r.behind().cases());
                    case CASES_LEFT_OUT -> cases(of, r, r.behind().casesLeftOut());
                    case ITEMS_WITHOUT_CASE -> texts(of, r, r.behind().itemsWithoutCase());
                    case RECHECK -> texts(of, r, r.behind().recheck());
                    case DROPPED_ITEMS -> texts(of, r, r.behind().droppedItems());
                    case LEFT_OUT -> throw new IllegalStateException("the records that are left out have no row");
                });
    }

    private static Stream<Entry> cases(RecordChecks.OfKind of, RecordChecks.Row row, List<String> caseIds) {
        return caseIds.stream().map(caseId -> new Entry(row.id(), of.kind().token(), caseId, "", "", null));
    }

    private static Stream<Entry> texts(RecordChecks.OfKind of, RecordChecks.Row row, List<String> texts) {
        return texts.stream().map(text -> new Entry(row.id(), of.kind().token(), null, text, "", null));
    }
}
