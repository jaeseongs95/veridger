// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.read;

import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.veridger.application.tests.CoverageReads.MilestoneCoverage;
import org.veridger.application.tests.CoverageReads;
import org.veridger.application.tests.PurposeChecks;
import org.veridger.application.tests.RecordChecks;
import org.veridger.application.tests.RecordEvidence;
import org.veridger.application.tests.TestStandings;
import org.veridger.application.write.TestMilestones;
import org.veridger.database.repository.KeysetPage;
import org.veridger.database.repository.ProjectRepository;
import org.veridger.database.repository.TestCaseRepository;
import org.veridger.database.repository.TestRunRepository;
import org.veridger.database.repository.TestTagRepository;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.LookupException;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.rule.CodeCoverage;
import org.veridger.domain.rule.TestCasePriority;
import org.veridger.domain.rule.TestCaseResult;
import org.veridger.domain.rule.TestCaseState;
import org.veridger.domain.rule.TestOutcome;
import org.veridger.domain.rule.TestStanding;
import org.veridger.domain.rule.TestTally;
import org.veridger.domain.rule.TestView;
import org.veridger.domain.value.IdOrder;
import org.veridger.domain.value.PageCursor;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.SpecId;
import org.veridger.domain.value.TestCaseId;
import org.veridger.domain.value.TestCaseText;
import org.veridger.domain.value.TestRunId;
import org.veridger.domain.value.Tokens;
import org.veridger.domain.value.VisibleText;

/**
 * Reads project-owned test cases, runs, gaps, and scopes for {@code ledger_tests}. Supported views:
 * {@code catalog}, {@code case}, {@code runs}, {@code run}, {@code gaps}, {@code scope}, and {@code tags}.
 */
@Service
@Transactional(readOnly = true)
@RequiredArgsConstructor
public class TestReadService {

    private static final int MAX_CONTAINS = 200;
    /** The parts of a result that did not pass that a page of results shows; the rest are counted. */
    private static final int UNMET_PARTS_SHOWN = 5;

    /**
     * Query parameters for {@code ledger_tests}. {@code specId}, {@code tag} and {@code withoutTest} narrow the catalog: to the
     * cases that check a specification, to those that carry a tag, and to those that no test checks.
     */
    public record Query(@Nullable String project, @Nullable String milestoneId, @Nullable String milestone,
            @Nullable String view, @Nullable String id, @Nullable String kind, @Nullable String state,
            @Nullable String priority, @Nullable String specId, @Nullable String tag, @Nullable Boolean withoutTest,
            @Nullable String contains,
            @Nullable Boolean unmetOnly, @Nullable Integer maxRows, @Nullable String cursor, @Nullable Boolean unlinked) {

        /** A query without the filter of the cases that no record links. */
        public Query(@Nullable String project, @Nullable String milestoneId, @Nullable String milestone,
                @Nullable String view, @Nullable String id, @Nullable String kind, @Nullable String state,
                @Nullable String priority, @Nullable String specId, @Nullable String tag, @Nullable Boolean withoutTest,
                @Nullable String contains, @Nullable Boolean unmetOnly, @Nullable Integer maxRows, @Nullable String cursor) {
            this(project, milestoneId, milestone, view, id, kind, state, priority, specId, tag, withoutTest, contains, unmetOnly,
                    maxRows, cursor, null);
        }

        /** Convenience constructor without the filters of the catalog other than a text. */
        public Query(@Nullable String project, @Nullable String milestoneId, @Nullable String milestone,
                @Nullable String view, @Nullable String id, @Nullable String contains, @Nullable Boolean unmetOnly,
                @Nullable Integer maxRows, @Nullable String cursor) {
            this(project, milestoneId, milestone, view, id, null, null, null, null, null, null, contains, unmetOnly, maxRows,
                    cursor);
        }
    }

    /** The test that checks a case, as the last sync of its suite gave it. */
    public record TestRow(String name, String suite, @Nullable String framework, @Nullable String path, boolean disabled) {
    }

    /**
     * One project-owned test case with its full specification for QA, the test that checks it (none when no sync linked one), the
     * milestones it is linked to, and the records that are linked to it as checked by it ({@code checks}). {@code view=case} also
     * gives its newest published result ({@code lastResult}).
     */
    public record CaseRow(String id, String kind, String title, @Nullable String summary, String purpose,
            @Nullable String preconditions,
            @Nullable String inputs, @Nullable String steps, @Nullable String expectedResult,
            @Nullable String postconditions, @Nullable String environment, @Nullable String priority,
            List<String> tags, @Nullable String priorId, String state, long version, @Nullable TestRow test,
            List<String> milestoneIds, List<CheckRef> checks, String createdBy, Instant createdAt, String updatedBy,
            Instant updatedAt, List<CheckRef> indirect, RecordEvidence.@Nullable LastResult lastResult) {
    }

    /** A record that a test case checks: its kind as the name of {@code op=test_link} takes it, and its id. */
    public record CheckRef(String entity, String id) {
    }

    /** One test run in short. */
    public record RunRow(String id, long runNo, String runKey, @Nullable String environment, String source,
            String state, int pass, int fail, int error, int skip, int flaky, String createdBy, Instant createdAt,
            @Nullable Instant publishedAt, @Nullable CodeCoverage coverage) {
    }

    /** What the test of a case gave for one set of values or one environment. */
    public record PartRow(@Nullable String variant, @Nullable String name, String outcome, boolean flaky,
            @Nullable Long durationMs, @Nullable String message) {
    }

    /**
     * One result of a run. {@code partCount} is the number of its parts. {@code unmetParts} are the gravest of its parts that did
     * not pass, so that a failure tells the values and the environment it came from, and {@code moreUnmetParts} counts the kept
     * parts that did not pass and are not listed.
     */
    public record ResultRow(String caseId, @Nullable String kind, @Nullable String title, String outcome, boolean flaky,
            int attempts, @Nullable Long durationMs, @Nullable String message, int partCount, List<PartRow> unmetParts,
            int moreUnmetParts) {
    }

    /** A case of a milestone or scope with where it stands and whether no test checks it. */
    public record GapRow(String caseId, @Nullable String kind, @Nullable String title, boolean withoutTest,
            String standing) {
    }

    /**
     * One link of a record to the cases that check it. {@code itemNo} and {@code itemText} are the item that the case checks, as the
     * text of the record reads now; {@code recheck} tells that the item it names is no longer in the text, and {@code itemText} is
     * then the text as it read when the link was made; {@code carried} tells that the link was carried from another item.
     */
    public record LinkRow(int linkNo, String mode, String kind, String pattern, @Nullable Integer itemNo,
            @Nullable String itemText, boolean carried, boolean recheck, String linkedBy, Instant linkedAt) {
    }

    /** One item of a specification or a task, with the cases that links name as checking it and where it stands by them. */
    public record ItemRow(int no, String text, List<String> caseIds, RecordChecks.ItemStanding standing) {
    }

    /**
     * A record with its links to the cases that check it: an issue, a task, a specification, an observed case of an issue, a decision
     * record or a work rule; for an issue or a task the milestone that judges it, and for a specification or a task its items;
     * the newest published result of each case that the record names.
     */
    public record LinksRow(String entity, String id, @Nullable String milestoneId, List<LinkRow> links, List<ItemRow> items,
            List<RecordEvidence.LastResult> lastResults) {
    }

    /** One tag of the project; {@code version} is the version to pass to a change of it. */
    public record TagRow(String code, String name, String state, long version) {
    }

    /**
     * A test case linked to a purpose as it stands in the milestone asked for ({@code standing} null when it is not of it), whether
     * it tries a way around the purpose, and the commit and time of its latest result; {@code otherCommit} tells that this commit
     * is not the one of the latest run of the milestone.
     */
    public record PurposeCaseRow(String caseId, String title, String kind, boolean bypass, @Nullable String standing,
            @Nullable String commit, @Nullable Instant at, boolean otherCommit) {
    }

    /**
     * A purpose of the project: its text, its state, the change that an agent proposed for a confirmed one ({@code proposedText},
     * empty for its retirement), and its version. With a milestone, where a confirmed purpose stands there with its end-to-end cases
     * and the other cases linked to it, which are kept for reference and do not count.
     */
    public record PurposeRow(String id, String text, String state, @Nullable String proposedText, long version,
            @Nullable String standing, List<PurposeCaseRow> endToEnd, List<PurposeCaseRow> reference) {
    }

    /** Structured response for all {@code ledger_tests} views. */
    public record View(String view, String projectId, @Nullable String milestoneId, @Nullable TestTally tally,
            @Nullable CaseRow testCase, @Nullable RunRow run, @Nullable List<CaseRow> cases,
            @Nullable List<RunRow> runs, @Nullable List<ResultRow> results, @Nullable List<GapRow> gaps,
            boolean truncated, @Nullable String nextCursor, @Nullable LinksRow links,
            @Nullable List<TagRow> tags, @Nullable MilestoneCoverage coverage, @Nullable List<PurposeRow> purposes,
            RecordChecks.@Nullable Coverage records) {

        /** A view with the purposes of a project and without the coverage of its records. */
        public View(String view, String projectId, @Nullable String milestoneId, @Nullable TestTally tally,
                @Nullable CaseRow testCase, @Nullable RunRow run, @Nullable List<CaseRow> cases,
                @Nullable List<RunRow> runs, @Nullable List<ResultRow> results, @Nullable List<GapRow> gaps,
                boolean truncated, @Nullable String nextCursor, @Nullable LinksRow links, @Nullable List<TagRow> tags,
                @Nullable MilestoneCoverage coverage, @Nullable List<PurposeRow> purposes) {
            this(view, projectId, milestoneId, tally, testCase, run, cases, runs, results, gaps, truncated, nextCursor, links,
                    tags, coverage, purposes, null);
        }

        /** A view with the code coverage of a milestone and without purposes. */
        public View(String view, String projectId, @Nullable String milestoneId, @Nullable TestTally tally,
                @Nullable CaseRow testCase, @Nullable RunRow run, @Nullable List<CaseRow> cases,
                @Nullable List<RunRow> runs, @Nullable List<ResultRow> results, @Nullable List<GapRow> gaps,
                boolean truncated, @Nullable String nextCursor, @Nullable LinksRow links, @Nullable List<TagRow> tags,
                @Nullable MilestoneCoverage coverage) {
            this(view, projectId, milestoneId, tally, testCase, run, cases, runs, results, gaps, truncated, nextCursor, links,
                    tags, coverage, null);
        }

        /** A view without the code coverage of a milestone, which only the list of its runs has. */
        public View(String view, String projectId, @Nullable String milestoneId, @Nullable TestTally tally,
                @Nullable CaseRow testCase, @Nullable RunRow run, @Nullable List<CaseRow> cases,
                @Nullable List<RunRow> runs, @Nullable List<ResultRow> results, @Nullable List<GapRow> gaps,
                boolean truncated, @Nullable String nextCursor, @Nullable LinksRow links, @Nullable List<TagRow> tags) {
            this(view, projectId, milestoneId, tally, testCase, run, cases, runs, results, gaps, truncated, nextCursor, links,
                    tags, null, null);
        }
    }

    private record Filter(String project, @Nullable String milestone, String view, @Nullable String id,
            TestCaseRepository.CaseFilter cases, boolean unmetOnly) {

        /** The key of the pages of a view that takes none of the filters of the catalog. */
        static Filter of(String project, String milestone, String view, @Nullable String id, boolean unmetOnly) {
            return new Filter(project, milestone, view, id, TestCaseRepository.CaseFilter.ALL, unmetOnly);
        }
    }

    private final ProjectRepository projects;
    private final TestMilestones milestones;
    private final TestCaseRepository caseRepo;
    private final CaseRows caseRows;
    private final LinkReads linkReads;
    private final TestTagRepository tags;
    private final TestRunRepository runs;
    private final TestStandings standings;
    private final CoverageReads coverages;
    private final PurposeChecks purposeChecks;
    private final RecordChecks recordChecks;
    private final Cursors cursors;

    /** Reads a view for a reader of the project of the query alone: the answer names no record of another project. */
    public View read(Query q) {
        return read(q, Set.of());
    }

    /**
     * Reads a view for a reader who may also read the projects of {@code readable}: a record that a case checks through a link
     * into another project is named only when the reader may read that project.
     */
    public View read(Query q, Set<String> readable) {
        String project = VisibleText.text("project_id", q.project(), false, true);
        if (project == null) {
            throw ValidationException.invalid("project_id", ValidationReason.REQUIRED);
        }
        if (!projects.existsById(ProjectId.of(project))) {
            throw new LookupException(LookupCode.NOT_FOUND, List.of("project", project));
        }
        String id = VisibleText.text("id", q.id(), false, true);
        TestView view = q.view() == null ? defaultView(id) : Tokens.parse("view", q.view(), TestView.values());
        int limit = cursors.maxRows(q.maxRows()).value();
        String contains = view == TestView.CATALOG
                ? VisibleText.text("contains", q.contains(), true, true, MAX_CONTAINS) : null;
        boolean unmetOnly = view == TestView.RUN && Boolean.TRUE.equals(q.unmetOnly());
        return switch (view) {
            case CATALOG -> catalog(project, q, contains, limit);
            case CASE -> singleCase(project, id, readable);
            case RUNS -> runList(project, q, limit);
            case RUN -> run(project, id, unmetOnly, limit, q.cursor());
            case GAPS -> gaps(project, q, limit);
            case LINKS -> links(project, id, limit, q.cursor());
            case TAGS -> tagList(project, limit, q.cursor());
            case PURPOSES -> purposes(project, q);
            case COVERAGE -> recordCoverage(project, q);
        };
    }

    private View catalog(String project, Query q, @Nullable String contains, int limit) {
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
        TestCaseRepository.CaseFilter wanted = new TestCaseRepository.CaseFilter(milestoneId, kind, state, priority,
                specId == null ? null : SpecId.of(specId).value(), tag, Boolean.TRUE.equals(q.withoutTest()), contains,
                Boolean.TRUE.equals(q.unlinked()));
        Filter filter = new Filter(project, milestoneId, "catalog", null, wanted, false);
        long after = cursors.decode(q.cursor(), PageCursor.Kind.TESTS, filter).map(Cursors.Position::number).orElse(0L);
        List<TestCaseRepository.Case> rows = caseRepo.casePage(project, wanted, after, limit + 1);
        List<TestCaseRepository.Case> slice = rows.size() > limit ? rows.subList(0, limit) : rows;
        CaseRows.CaseLinks links = caseRows.links(project, slice);
        Page<CaseRow> page = page(rows, limit, filter, c -> CaseRows.caseRow(c, links), c -> Long.toString(c.caseNo()));
        TestTally tally = milestoneId == null ? null : TestTally.of(standings.of(project, milestoneId).values());
        return new View("catalog", project, milestoneId, tally, null, null, page.items(), null, null, null,
                page.truncated(), page.nextCursor(), null, null);
    }

    private View singleCase(String project, @Nullable String id, Set<String> readable) {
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
                null, null, false, null, null, null);
    }

    private View runList(String project, Query q, int limit) {
        TestMilestones.Milestone milestone = milestones.milestone(project, q.milestoneId(), q.milestone());
        Filter filter = Filter.of(project, milestone.id(), "runs", null, false);
        long before = cursors.decode(q.cursor(), PageCursor.Kind.TESTS, filter).map(Cursors.Position::number)
                .orElse(Long.MAX_VALUE);
        List<TestRunRepository.Run> rows = runs.runPage(project, milestone.id(), before, limit + 1);
        Map<String, CodeCoverage> measured = coverages.ofRuns(rows.stream().map(TestRunRepository.Run::id).toList());
        Page<RunRow> page = page(rows, limit, filter, r -> runRow(r, measured.get(r.id())), r -> Long.toString(r.runNo()));
        return new View("runs", project, milestone.id(), null, null, null, null, page.items(), null, null,
                page.truncated(), page.nextCursor(), null, null, coverages.ofMilestone(project, milestone.id()));
    }

    private View run(String project, @Nullable String id, boolean unmetOnly, int limit, @Nullable String cursor) {
        if (id == null) {
            throw ValidationException.invalid("id", ValidationReason.REQUIRED);
        }
        String runId = TestRunId.of(id).value();
        TestRunRepository.Run run = runs.run(runId).filter(r -> Objects.equals(r.projectId(), project))
                .orElseThrow(() -> new LookupException(LookupCode.NOT_FOUND, List.of("test_run", runId)));
        Filter filter = Filter.of(project, run.milestoneId(), "run", runId, unmetOnly);
        String after = cursors.decode(cursor, PageCursor.Kind.TESTS, filter).map(Cursors.Position::id).orElse("");
        List<TestRunRepository.Result> rows = runs.resultPage(runId, after, unmetOnly, limit + 1);
        List<String> caseIds = rows.stream().map(TestRunRepository.Result::caseId).toList();
        Map<String, TestCaseRepository.Case> cases = caseRepo.cases(caseIds);
        Map<String, TestCaseResult> results = runs.resultsAmong(runId, caseIds);
        Page<ResultRow> page = page(rows, limit, filter, r -> {
            TestCaseRepository.Case c = cases.get(r.caseId());
            return resultRow(r.caseId(), c, results.get(r.caseId()));
        }, TestRunRepository.Result::caseId);
        return new View("run", project, run.milestoneId(), null, null, runRow(run, coverages.ofRuns(List.of(runId)).get(runId)), null, null,
                page.items(),
                null, page.truncated(), page.nextCursor(), null, null);
    }

    private View gaps(String project, Query q, int limit) {
        TestMilestones.Milestone milestone = milestones.milestone(project, q.milestoneId(), q.milestone());
        Map<String, TestStanding> all = standings.of(project, milestone.id());
        Filter filter = Filter.of(project, milestone.id(), "gaps", null, false);
        String after = cursors.decode(q.cursor(), PageCursor.Kind.TESTS, filter).map(Cursors.Position::id).orElse("");
        List<Map.Entry<String, TestStanding>> unmet = all.entrySet().stream().filter(e -> !e.getValue().satisfied())
                .filter(e -> IdOrder.BY_NUMBER.compare(e.getKey(), after) > 0)
                .sorted(Map.Entry.comparingByKey(IdOrder.BY_NUMBER))
                .limit(limit + 1L).toList();
        Page<GapRow> page = page(unmet, limit, filter, caseRows.gapRows(project, unmet), Map.Entry::getKey);
        return new View("gaps", project, milestone.id(), TestTally.of(all.values()), null, null, null, null, null,
                page.items(), page.truncated(), page.nextCursor(), null, null);
    }

    private View links(String project, @Nullable String id, int limit, @Nullable String cursor) {
        if (id == null) {
            throw ValidationException.invalid("id", ValidationReason.REQUIRED);
        }
        LinkReads.Links links = linkReads.of(project, id);
        LinksRow row = links.row();
        String milestoneId = row.milestoneId();
        if (milestoneId == null) {
            return new View("links", project, null, TestTally.EMPTY, null, null, null, null, null, List.of(),
                    false, null, row, null);
        }
        Filter filter = Filter.of(project, milestoneId, "links", row.id(), false);
        String after = cursors.decode(cursor, PageCursor.Kind.TESTS, filter).map(Cursors.Position::id).orElse("");
        Map<String, TestStanding> inScope = links.standings();
        List<Map.Entry<String, TestStanding>> rows = inScope.entrySet().stream()
                .filter(e -> IdOrder.BY_NUMBER.compare(e.getKey(), after) > 0)
                .sorted(Map.Entry.comparingByKey(IdOrder.BY_NUMBER)).limit(limit + 1L).toList();
        Page<GapRow> page = page(rows, limit, filter, caseRows.gapRows(project, rows), Map.Entry::getKey);
        return new View("links", project, milestoneId,
                TestTally.of(inScope.values()), null, null, null, null, null,
                page.items(), page.truncated(), page.nextCursor(), row, null);
    }

    /**
     * The purposes of the project; with a milestone, the confirmed ones as they stand there, the ones not checked first. A project
     * has few purposes, so they come in one page.
     */
    private View purposes(String project, Query q) {
        boolean named = !VisibleText.isBlank("milestone_id", q.milestoneId()) || !VisibleText.isBlank("milestone", q.milestone());
        if (!named) {
            List<PurposeRow> rows = purposeChecks.ofProject(project).stream().map(p -> new PurposeRow(p.id(), p.text(),
                    p.state().name(), p.proposedText(), p.version(), null, List.of(), List.of())).toList();
            return new View("purposes", project, null, null, null, null, null, null, null, null, false, null, null, null, null,
                    rows);
        }
        String milestoneId = milestones.milestone(project, q.milestoneId(), q.milestone()).id();
        List<PurposeRow> rows = purposeChecks.ofMilestone(project, milestoneId).stream().map(c -> new PurposeRow(
                c.purpose().id(), c.purpose().text(), c.purpose().state().name(), c.purpose().proposedText(),
                c.purpose().version(), c.standing().name(), purposeCases(c.endToEnd()), purposeCases(c.reference()))).toList();
        return new View("purposes", project, milestoneId, null, null, null, null, null, null, null, false, null, null, null, null,
                rows);
    }

    /**
     * How far the records are checked: with a milestone its issues, specifications and tasks, without one the records of the
     * project that belong to no milestone.
     */
    private View recordCoverage(String project, Query q) {
        boolean named = !VisibleText.isBlank("milestone_id", q.milestoneId()) || !VisibleText.isBlank("milestone", q.milestone());
        String milestoneId = named ? milestones.milestone(project, q.milestoneId(), q.milestone()).id() : null;
        RecordChecks.Coverage found = milestoneId == null ? recordChecks.project(project)
                : recordChecks.milestone(project, milestoneId);
        return new View("coverage", project, milestoneId, null, null, null, null, null, null, null, false, null, null, null,
                null, null, found);
    }

    private static List<PurposeCaseRow> purposeCases(List<PurposeChecks.Check> checks) {
        return checks.stream().map(c -> new PurposeCaseRow(c.caseId(), c.title(), c.kind(), c.bypass(),
                c.standing() == null ? null : c.standing().token(), c.commit(), c.at(), c.otherCommit())).toList();
    }

    private View tagList(String project, int limit, @Nullable String cursor) {
        Filter filter = new Filter(project, null, "tags", null, TestCaseRepository.CaseFilter.ALL, false);
        String after = cursors.decode(cursor, PageCursor.Kind.TESTS, filter).map(Cursors.Position::id).orElse("");
        Page<TagRow> page = page(tags.page(project, after, limit + 1), limit, filter,
                t -> new TagRow(t.code(), t.name(), t.state().token(), t.version()), TestTagRepository.Tag::code);
        return new View("tags", project, null, null, null, null, null, null, null, null, page.truncated(),
                page.nextCursor(), null, page.items());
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

    private <T, R> Page<R> page(List<T> rows, int limit, Filter filter, Function<T, R> view, Function<T, String> id) {
        boolean truncated = rows.size() > limit;
        return cursors.page(new KeysetPage<>(truncated ? rows.subList(0, limit) : rows, truncated), PageCursor.Kind.TESTS,
                filter, view, _ -> null, id);
    }

    private static RunRow runRow(TestRunRepository.Run r, @Nullable CodeCoverage coverage) {
        return new RunRow(r.id(), r.runNo(), r.runKey(), r.environment(), r.source().name(), r.state().name(),
                r.pass(), r.fail(), r.error(), r.skip(), r.flaky(), r.createdBy(), r.createdAt(), r.publishedAt(), coverage);
    }

    private static TestView defaultView(@Nullable String id) {
        if (id == null) {
            return TestView.CATALOG;
        }
        return TestRunId.FORMAT.matcher(id).matches() ? TestView.RUN : TestView.CASE;
    }
}
